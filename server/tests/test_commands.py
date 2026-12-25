from conftest import register, upload


def test_checkin_updates_last_seen_state_and_returns_rules(client):
    device_id = register(client)
    client.patch(f"/devices/{device_id}/sync-rules", json={"video": False})

    response = client.post(
        f"/devices/{device_id}/checkin", json={"hidden_icon": True, "paused": False}
    )
    assert response.status_code == 200
    payload = response.json()
    assert payload["device"]["hidden_icon"] is True
    assert payload["device"]["last_seen_at"] is not None
    assert payload["sync_rules"] == {"photo": True, "video": False, "audio": True}
    assert payload["commands"] == []

    listed = client.get("/devices").json()[0]
    assert listed["hidden_icon"] is True
    assert listed["last_seen_at"] is not None
    assert listed["sync_rules"]["video"] is False


def test_queue_commands_pending_and_ack(client):
    device_id = register(client)
    for command_type in ("pause", "unhide", "rescan"):
        queued = client.post(
            f"/devices/{device_id}/commands", json={"type": command_type}
        )
        assert queued.status_code == 201
        assert queued.json()["type"] == command_type
        assert queued.json()["status"] == "pending"

    device = client.get("/devices").json()[0]
    assert device["paused"] is True
    assert device["hidden_icon"] is False

    pending = client.get(f"/devices/{device_id}/commands/pending").json()
    assert [c["type"] for c in pending] == ["pause", "unhide", "rescan"]
    assert all(c["status"] == "pending" for c in pending)

    first = pending[0]
    acked = client.post(
        f"/devices/{device_id}/commands/{first['id']}/ack"
    )
    assert acked.status_code == 200
    assert acked.json()["status"] == "done"
    assert acked.json()["acknowledged_at"] is not None

    # Ack is idempotent.
    acked_again = client.post(f"/devices/{device_id}/commands/{first['id']}/ack")
    assert acked_again.status_code == 200
    assert acked_again.json()["acknowledged_at"] == acked.json()["acknowledged_at"]

    pending_after = client.get(f"/devices/{device_id}/commands/pending").json()
    assert [c["type"] for c in pending_after] == ["unhide", "rescan"]

    # Resume clears paused immediately server-side.
    client.post(f"/devices/{device_id}/commands", json={"type": "resume"})
    assert client.get("/devices").json()[0]["paused"] is False


def test_unhide_ack_clears_hidden_icon_after_stale_checkin(client):
    device_id = register(client)
    client.post(f"/devices/{device_id}/checkin", json={"hidden_icon": True})
    queued = client.post(
        f"/devices/{device_id}/commands", json={"type": "unhide"}
    ).json()
    assert client.get("/devices").json()[0]["hidden_icon"] is False
    # Phone reports stale hidden state before it sees the queued command.
    client.post(f"/devices/{device_id}/checkin", json={"hidden_icon": True})
    assert client.get("/devices").json()[0]["hidden_icon"] is True
    client.post(f"/devices/{device_id}/commands/{queued['id']}/ack")
    assert client.get("/devices").json()[0]["hidden_icon"] is False


def test_invalid_command_and_unknown_device(client):
    device_id = register(client)
    assert (
        client.post(
            f"/devices/{device_id}/commands", json={"type": "explode"}
        ).status_code
        == 422
    )
    assert (
        client.post("/devices/999/commands", json={"type": "pause"}).status_code == 404
    )
    assert client.get("/devices/999/commands/pending").status_code == 404
    assert client.post("/devices/999/checkin", json={}).status_code == 404
    assert client.post(f"/devices/{device_id}/commands/999/ack").status_code == 404


def test_forget_revokes_device_immediately(client, app):
    device_id = register(client, "Stolen phone")
    other_id = register(client, "Other phone")
    file_payload = upload(client, device_id, "/DCIM/pic.jpg", b"photo bytes", chunk_size=4)
    queued_pause = client.post(
        f"/devices/{device_id}/commands", json={"type": "pause"}
    ).json()

    forget = client.post(f"/devices/{device_id}/commands", json={"type": "forget"})
    assert forget.status_code == 201
    assert forget.json()["type"] == "forget"
    assert forget.json()["status"] == "done"

    # Device disappears from the active list, other device stays.
    listed = client.get("/devices").json()
    assert [d["id"] for d in listed] == [other_id]

    # Every phone-facing endpoint rejects the revoked device.
    assert client.post(f"/devices/{device_id}/checkin", json={}).status_code == 403
    assert client.get(f"/devices/{device_id}/commands/pending").status_code == 403
    assert (
        client.post(
            f"/devices/{device_id}/commands/{queued_pause['id']}/ack"
        ).status_code
        == 403
    )
    assert (
        client.post(f"/devices/{device_id}/commands", json={"type": "resume"}).status_code
        == 403
    )
    assert (
        client.patch(f"/devices/{device_id}/sync-rules", json={"photo": False}).status_code
        == 403
    )
    assert (
        client.post(
            "/files/check",
            json={"device_id": device_id, "hash": file_payload["hash"]},
        ).status_code
        == 403
    )
    assert (
        client.post(
            "/files/upload",
            json={
                "device_id": device_id,
                "hash": file_payload["hash"],
                "original_path": "/DCIM/new.jpg",
                "size": 3,
                "chunk_size": 4,
            },
        ).status_code
        == 403
    )

    # Previously synced files remain browseable on the PC.
    library = client.get("/library").json()["files"]
    assert len(library) == 1
    assert library[0]["id"] == file_payload["id"]
    assert client.get(f"/files/{file_payload['id']}/versions").status_code == 200
    assert (app.state.data_dir / str(device_id) / file_payload["hash"]).exists()
