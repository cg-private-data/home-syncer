from datetime import timedelta

import pytest

from sqlalchemy import inspect

from app.db import init_db, make_engine
from app.models import Base, RemoteAction
from app.timeutil import utcnow
from conftest import register, upload


def test_remote_actions_table_is_additive_for_existing_databases(tmp_path):
    engine = make_engine(tmp_path / "existing.db")
    try:
        for table in Base.metadata.sorted_tables:
            if table.name != "remote_actions":
                table.create(engine, checkfirst=True)
        init_db(engine)
        assert inspect(engine).has_table("remote_actions")
    finally:
        engine.dispose()


def create_action(client, device_id, action_type, payload):
    response = client.post(
        f"/devices/{device_id}/actions",
        json={"type": action_type, "payload": payload},
    )
    assert response.status_code == 201, response.text
    return response.json()


def test_checkin_delivers_typed_actions_and_terminal_status_clears_payload(client):
    device_id = register(client)
    secret_text = "Meet me at 7"
    action = create_action(
        client,
        device_id,
        "compose_message",
        {"recipient": "+15551234567", "text": secret_text},
    )

    assert action["status"] == "pending"
    assert "payload" not in action
    delivered = client.post(f"/devices/{device_id}/checkin", json={}).json()["actions"]
    assert delivered == [
        {
            "id": action["id"],
            "device_id": device_id,
            "type": "compose_message",
            "status": "pending",
            "result": None,
            "created_at": action["created_at"],
            "expires_at": action["expires_at"],
            "completed_at": None,
            "payload": {"recipient": "+15551234567", "text": secret_text},
        }
    ]

    handed_off = client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "handed_off", "detail": "message composer opened"},
    )
    assert handed_off.status_code == 200
    assert handed_off.json()["status"] == "handed_off"
    assert "payload" not in handed_off.json()
    assert client.post(f"/devices/{device_id}/checkin", json={}).json()["actions"] == []

    # Duplicate acknowledgement is idempotent and does not restore payload data.
    repeated = client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "handed_off"},
    )
    assert repeated.status_code == 200
    assert repeated.json()["status"] == "handed_off"


def test_blocked_action_can_be_retried_but_declined_action_cannot(client):
    device_id = register(client)
    action = create_action(client, device_id, "launch_app", {})
    blocked = client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "blocked", "detail": "notifications disabled"},
    )
    assert blocked.status_code == 200
    assert blocked.json()["status"] == "blocked"
    assert client.post(f"/devices/{device_id}/checkin", json={}).json()["actions"] == []

    retried = client.post(f"/devices/{device_id}/actions/{action['id']}/retry")
    assert retried.status_code == 200
    assert retried.json()["status"] == "pending"
    assert len(client.post(f"/devices/{device_id}/checkin", json={}).json()["actions"]) == 1

    declined = client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "declined"},
    )
    assert declined.status_code == 200
    assert declined.json()["status"] == "declined"
    assert client.post(f"/devices/{device_id}/actions/{action['id']}/retry").status_code == 409


def test_expired_actions_are_not_delivered_and_payload_is_cleared(client, app):
    device_id = register(client)
    action = create_action(client, device_id, "share_text", {"text": "private note"})
    with app.state.SessionLocal() as session:
        row = session.get(RemoteAction, action["id"])
        row.expires_at = utcnow() - timedelta(seconds=1)
        session.commit()

    response = client.post(f"/devices/{device_id}/checkin", json={})
    assert response.status_code == 200
    assert response.json()["actions"] == []
    recent = client.get(f"/devices/{device_id}/actions").json()["actions"]
    assert recent[0]["status"] == "expired"
    assert recent[0]["result"] == "expired before execution"
    with app.state.SessionLocal() as session:
        assert session.get(RemoteAction, action["id"]).payload_json is None


@pytest.mark.parametrize(
    ("action_type", "payload"),
    [
        ("open_url", {"url": "javascript:alert(1)"}),
        ("open_url", {"url": "https://user:password@example.test/"}),
        ("open_url", {"url": "ftp://example.test/"}),
        ("open_url", {"url": "https://example.test/ path"}),
        ("launch_app", {"package": "com.example.anything"}),
        ("share_text", {"text": ""}),
        ("share_text", {"text": "x" * 8193}),
        ("compose_message", {"recipient": "not a phone", "text": "hello"}),
        ("compose_message", {"recipient": "++15551234567", "text": "hello"}),
        ("compose_message", {"recipient": "+15551234567", "text": "\n  "}),
        ("open_file", {"file_id": True}),
        ("open_file", {"file_id": 0}),
        ("open_file", {"file_id": "12"}),
    ],
)
def test_invalid_remote_action_payload_is_rejected(client, action_type, payload):
    device_id = register(client)
    response = client.post(
        f"/devices/{device_id}/actions",
        json={"type": action_type, "payload": payload},
    )
    assert response.status_code == 422


def test_valid_urls_and_library_files_can_be_queued(client):
    device_id = register(client)
    url_action = create_action(
        client, device_id, "open_url", {"url": "https://video.example/watch?v=42"}
    )
    assert url_action["type"] == "open_url"

    media = upload(
        client,
        device_id,
        "/DCIM/clip.mp4",
        b"video bytes",
        mime_type="video/mp4",
    )
    file_action = create_action(
        client, device_id, "open_file", {"file_id": media["id"]}
    )
    assert file_action["type"] == "open_file"
    delivered_file = client.post(f"/devices/{device_id}/checkin", json={}).json()["actions"][1]
    assert delivered_file["payload"] == {
        "file_id": media["id"],
        "file_name": "clip.mp4",
        "mime_type": "video/mp4",
        "size": len(b"video bytes"),
    }
    missing = client.post(
        f"/devices/{device_id}/actions",
        json={"type": "open_file", "payload": {"file_id": 9999}},
    )
    assert missing.status_code == 404


def test_forgetting_device_clears_pending_action_payload(client, app):
    device_id = register(client)
    action = create_action(
        client, device_id, "compose_message", {"recipient": "+15551234567", "text": "private"}
    )
    forgotten = client.post(
        f"/devices/{device_id}/commands", json={"type": "forget"}
    )
    assert forgotten.status_code == 201
    assert client.post(f"/devices/{device_id}/checkin", json={}).status_code == 403
    with app.state.SessionLocal() as session:
        row = session.get(RemoteAction, action["id"])
        assert row.status == "failed"
        assert row.payload_json is None
        assert row.result == "device forgotten"


def test_action_device_boundaries_and_status_validation(client):
    device_id = register(client)
    other_id = register(client, "Other phone")
    action = create_action(client, device_id, "share_text", {"text": "hello"})

    assert client.post(f"/devices/999/actions", json={"type": "launch_app", "payload": {}}).status_code == 404
    assert client.get(f"/devices/{device_id}/actions").status_code == 200
    assert client.post(
        f"/devices/{other_id}/actions/{action['id']}/status",
        json={"status": "handed_off"},
    ).status_code == 404
    assert client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "pending"},
    ).status_code == 422
    assert client.post(
        f"/devices/{device_id}/actions/{action['id']}/status",
        json={"status": "failed", "detail": "x" * 201},
    ).status_code == 422
    assert client.post(f"/devices/{device_id}/actions/999/retry").status_code == 404
