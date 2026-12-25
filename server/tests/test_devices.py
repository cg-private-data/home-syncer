def test_health(client):
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_register_and_list_device(client):
    response = client.post("/devices/register", json={"name": "  Anton's Pixel  "})
    assert response.status_code == 201
    payload = response.json()
    assert payload["id"] >= 1
    assert payload["name"] == "Anton's Pixel"
    assert payload["paused"] is False
    assert payload["hidden_icon"] is False
    assert payload["last_seen_at"] is None
    assert payload["revoked"] is False
    assert payload["sync_rules"] == {"photo": True, "video": True, "audio": True}
    assert payload["storage_used"] == 0

    listed = client.get("/devices")
    assert listed.status_code == 200
    devices = listed.json()
    assert len(devices) == 1
    assert devices[0]["id"] == payload["id"]
    assert devices[0]["server_registered_at"].endswith("Z")


def test_register_default_name(client):
    response = client.post("/devices/register", json={})
    assert response.status_code == 201
    assert response.json()["name"] == "Android device"


def test_register_rejects_blank_name(client):
    assert client.post("/devices/register", json={"name": "   "}).status_code == 422
    assert client.post("/devices/register", json={"name": ""}).status_code == 422


def test_sync_rules_patch(client):
    device_id = client.post("/devices/register", json={"name": "Phone"}).json()["id"]
    response = client.patch(
        f"/devices/{device_id}/sync-rules", json={"video": False, "audio": False}
    )
    assert response.status_code == 200
    assert response.json()["sync_rules"] == {
        "photo": True,
        "video": False,
        "audio": False,
    }
    listed = client.get("/devices").json()[0]
    assert listed["sync_rules"] == {"photo": True, "video": False, "audio": False}

    # Partial patch leaves the other rules untouched.
    response = client.patch(f"/devices/{device_id}/sync-rules", json={"video": True})
    assert response.json()["sync_rules"] == {
        "photo": True,
        "video": True,
        "audio": False,
    }


def test_sync_rules_errors(client):
    assert client.patch("/devices/999/sync-rules", json={"photo": False}).status_code == 404
    device_id = client.post("/devices/register", json={"name": "Phone"}).json()["id"]
    assert client.patch(f"/devices/{device_id}/sync-rules", json={}).status_code == 400
    assert (
        client.patch(f"/devices/{device_id}/sync-rules", json={"photo": "yes"}).status_code
        == 422
    )


def test_settings_paths_are_created(tmp_path):
    from app.config import Settings
    from app.main import create_app

    app = create_app(
        Settings(
            _env_file=None,
            data_dir=tmp_path / "nested" / "data",
            db_path=tmp_path / "nested" / "db.sqlite",
        )
    )
    assert app.state.data_dir.is_dir()
    assert app.state.data_dir == (tmp_path / "nested" / "data").resolve()
