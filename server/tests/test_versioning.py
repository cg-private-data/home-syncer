from conftest import register, sha256, upload


def _version_two(client, device_id):
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)
    return v1, v2


def test_versions_chain_and_current(client):
    device_id = register(client)
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)
    v3 = upload(client, device_id, "/DCIM/trip.jpg", b"version-333", chunk_size=4)

    assert v1["version_of"] is None
    assert v2["version_of"] == v1["id"]
    assert v3["version_of"] == v2["id"]

    payload = client.get(f"/files/{v1['id']}/versions").json()
    assert payload["version_count"] == 3
    assert payload["current_version_id"] == v3["id"]
    assert [v["id"] for v in payload["versions"]] == [v3["id"], v2["id"], v1["id"]]
    assert [v["is_current"] for v in payload["versions"]] == [True, False, False]
    assert payload["device_name"] == "Test phone"
    assert payload["original_path"] == "/DCIM/trip.jpg"

    # Library shows one logical file (the current version) and its count.
    files = client.get("/library").json()["files"]
    assert len(files) == 1
    assert files[0]["id"] == v3["id"]
    assert files[0]["is_current"] is True
    assert files[0]["version_count"] == 3


def test_different_paths_do_not_chain(client):
    device_id = register(client)
    a = upload(client, device_id, "/DCIM/a.jpg", b"same bytes", chunk_size=4)
    b = upload(client, device_id, "/DCIM/b.jpg", b"other data", chunk_size=4)
    assert b["version_of"] is None
    payload = client.get(f"/files/{b['id']}/versions").json()
    assert payload["version_count"] == 1
    assert payload["versions"][0]["id"] == b["id"]


def test_restore_creates_new_current_version(client, app):
    device_id = register(client)
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)

    restore = client.post(f"/files/{v1['id']}/restore")
    assert restore.status_code == 201
    restored = restore.json()
    assert restored["id"] != v1["id"]
    assert restored["hash"] == v1["hash"]
    assert restored["size"] == len(b"version-1")
    assert restored["version_of"] == v2["id"]
    assert restored["is_current"] is True

    payload = client.get(f"/files/{v1['id']}/versions").json()
    assert payload["version_count"] == 3
    assert payload["current_version_id"] == restored["id"]
    assert [v["id"] for v in payload["versions"]] == [
        restored["id"],
        v2["id"],
        v1["id"],
    ]
    # Blob for the restored content was reused, not copied.
    blob = app.state.data_dir / str(device_id) / v1["hash"]
    assert blob.read_bytes() == b"version-1"

    # Restoring the already-current version is a no-op.
    again = client.post(f"/files/{restored['id']}/restore")
    assert again.status_code == 200
    assert again.json()["id"] == restored["id"]
    assert client.get(f"/files/{v1['id']}/versions").json()["version_count"] == 3


def test_delete_middle_version_reparents_and_removes_unreferenced_blob(client, app):
    device_id = register(client)
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)
    v3 = upload(client, device_id, "/DCIM/trip.jpg", b"version-333", chunk_size=4)

    assert client.delete(f"/files/{v2['id']}").status_code == 204
    assert not (app.state.data_dir / str(device_id) / v2["hash"]).exists()

    payload = client.get(f"/files/{v3['id']}/versions").json()
    assert payload["version_count"] == 2
    assert [v["id"] for v in payload["versions"]] == [v3["id"], v1["id"]]
    # v3 now follows v1 directly.
    assert payload["versions"][0]["version_of"] == v1["id"]
    assert payload["versions"][1]["version_of"] is None

    # Delete current version: the prior version becomes current.
    assert client.delete(f"/files/{v3['id']}").status_code == 204
    assert not (app.state.data_dir / str(device_id) / v3["hash"]).exists()
    remaining = client.get(f"/files/{v1['id']}/versions").json()
    assert remaining["version_count"] == 1
    assert remaining["current_version_id"] == v1["id"]
    assert (app.state.data_dir / str(device_id) / v1["hash"]).exists()


def test_delete_keeps_blob_when_another_version_references_it(client, app):
    device_id = register(client)
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)
    restored = client.post(f"/files/{v1['id']}/restore").json()
    assert restored["hash"] == v1["hash"]

    # Both v1 and the restored row reference the same blob.
    assert client.delete(f"/files/{restored['id']}").status_code == 204
    blob = app.state.data_dir / str(device_id) / v1["hash"]
    assert blob.exists()
    assert client.get(f"/files/{v1['id']}/versions").json()["version_count"] == 2

    assert client.delete(f"/files/{v1['id']}").status_code == 204
    assert not blob.exists()
    assert (
        client.get(f"/files/{v2['id']}/versions").json()["current_version_id"] == v2["id"]
    )


def test_delete_after_upload_keeps_upload_complete_idempotent(client):
    device_id = register(client)
    data = b"content"
    file_payload = upload(client, device_id, "/DCIM/a.jpg", data, chunk_size=4)
    upload_id = client.get("/library").json()["files"][0]["id"]  # file id, just sanity
    assert upload_id == file_payload["id"]
    assert client.delete(f"/files/{file_payload['id']}").status_code == 204
    assert client.get("/library").json()["files"] == []
    assert client.get(f"/files/{file_payload['id']}/versions").status_code == 404


def test_missing_resources_return_404(client):
    assert client.get("/files/999/versions").status_code == 404
    assert client.post("/files/999/restore").status_code == 404
    assert client.delete("/files/999").status_code == 404
    assert client.delete("/files/999/versions").status_code == 404


def test_delete_all_versions_endpoint_removes_file_and_unreferenced_blobs(client, app):
    device_id = register(client)
    v1 = upload(client, device_id, "/DCIM/trip.jpg", b"version-1", chunk_size=4)
    v2 = upload(client, device_id, "/DCIM/trip.jpg", b"version-22", chunk_size=4)
    other = upload(client, device_id, "/DCIM/other.jpg", b"other-bytes", chunk_size=4)
    copy = upload(client, device_id, "/DCIM/copy.jpg", b"version-22", chunk_size=4)

    response = client.delete(f"/files/{v2['id']}/versions")
    assert response.status_code == 200
    payload = response.json()
    assert payload["deleted_count"] == 2
    assert payload["original_path"] == "/DCIM/trip.jpg"
    assert payload["stats"]["total_files"] == 2
    assert payload["stats"]["all_count"] == 2
    assert payload["stats"]["total_bytes"] == 21
    assert payload["stats"]["total_bytes_label"] == "21 B"
    assert payload["stats"]["latest_at_label"] not in ("", "Not yet")

    assert not (app.state.data_dir / str(device_id) / v1["hash"]).exists()
    # v2's content is still referenced by copy.jpg, so its shared blob stays.
    assert (app.state.data_dir / str(device_id) / v2["hash"]).exists()
    assert client.get(f"/files/{v1['id']}/versions").status_code == 404
    assert client.get(f"/files/{v2['id']}/versions").status_code == 404
    library = client.get("/library").json()["files"]
    assert sorted(f["original_path"] for f in library) == [
        "/DCIM/copy.jpg",
        "/DCIM/other.jpg",
    ]
    assert client.get(f"/files/{copy['id']}/download").content == b"version-22"
    assert client.get(f"/files/{other['id']}/download").content == b"other-bytes"


def test_version_hash_dedup_reports_known_after_version_change(client):
    device_id = register(client)
    data = b"new version bytes"
    upload(client, device_id, "/DCIM/a.jpg", data, chunk_size=4)
    upload(client, device_id, "/DCIM/a.jpg", b"changed", chunk_size=4)
    hash_value = sha256(data)
    known = client.post(
        "/files/check", json={"device_id": device_id, "hash": hash_value}
    ).json()
    # The old version's blob still exists on the server.
    assert known == {"known": True}
