import hashlib

from conftest import register, sha256, upload


def test_file_check_unknown_and_invalid(client):
    device_id = register(client)
    good_hash = sha256(b"never uploaded")
    response = client.post(
        "/files/check", json={"device_id": device_id, "hash": good_hash}
    )
    assert response.status_code == 200
    assert response.json() == {"known": False}

    assert (
        client.post(
            "/files/check", json={"device_id": device_id, "hash": "not-a-hash"}
        ).status_code
        == 422
    )
    assert (
        client.post(
            "/files/check", json={"device_id": 9999, "hash": good_hash}
        ).status_code
        == 404
    )


def test_chunked_upload_resume_and_dedup(client, app):
    device_id = register(client)
    data = b"hello world!!"  # 13 bytes, chunk_size 4 -> 4 chunks (4,4,4,1)
    file_hash = sha256(data)

    partial = upload(
        client, device_id, "/DCIM/Camera/photo.jpg", data, send_chunks=[0, 1]
    )
    upload_id = partial["upload_id"]
    assert partial["session"]["total_chunks"] == 4
    assert partial["session"]["received_chunks"] == []

    status = client.get(f"/files/upload/{upload_id}")
    assert status.status_code == 200
    assert status.json()["received_chunks"] == [0, 1]

    incomplete = client.post(f"/files/upload/{upload_id}/complete")
    assert incomplete.status_code == 409
    assert incomplete.json()["detail"]["missing_chunks"] == [2, 3]

    # Restarting with the same parameters resumes the same session.
    restarted = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": file_hash,
            "original_path": "/DCIM/Camera/photo.jpg",
            "size": len(data),
            "mime_type": "image/jpeg",
            "chunk_size": 4,
        },
    )
    assert restarted.status_code == 200
    assert restarted.json()["upload_id"] == upload_id
    assert restarted.json()["received_chunks"] == [0, 1]

    # Wrong chunk length is rejected and not stored.
    bad = client.put(
        f"/files/upload/{upload_id}/chunks/2",
        content=b"too short",
        headers={"Content-Type": "application/octet-stream"},
    )
    assert bad.status_code == 400

    for index in (2, 3):
        chunk = data[index * 4 : index * 4 + 4]
        put = client.put(
            f"/files/upload/{upload_id}/chunks/{index}",
            content=chunk,
            headers={"Content-Type": "application/octet-stream"},
        )
        assert put.status_code == 200
    assert put.json()["received_chunks"] == [0, 1, 2, 3]

    complete = client.post(f"/files/upload/{upload_id}/complete")
    assert complete.status_code == 201
    file_payload = complete.json()
    assert file_payload["hash"] == file_hash
    assert file_payload["original_path"] == "/DCIM/Camera/photo.jpg"
    assert file_payload["size"] == len(data)
    assert file_payload["version_of"] is None
    assert file_payload["is_current"] is True

    blob = app.state.data_dir / str(device_id) / file_hash
    assert blob.read_bytes() == data

    # Completing again is idempotent and does not create a second row.
    again = client.post(f"/files/upload/{upload_id}/complete")
    assert again.status_code == 200
    assert again.json()["id"] == file_payload["id"]
    assert len(client.get("/library").json()["files"]) == 1

    check = client.post("/files/check", json={"device_id": device_id, "hash": file_hash})
    assert check.json() == {"known": True}


def test_upload_single_chunk_and_zero_byte(client, app):
    device_id = register(client)
    small = upload(
        client, device_id, "/Music/note.mp3", b"tiny", mime_type="audio/mpeg", chunk_size=1024
    )
    assert small["size"] == 4

    empty_hash = hashlib.sha256(b"").hexdigest()
    start = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": empty_hash,
            "original_path": "/Music/empty.m4a",
            "size": 0,
            "mime_type": "audio/mp4",
            "chunk_size": 4,
        },
    )
    assert start.status_code == 200
    assert start.json()["total_chunks"] == 0
    complete = client.post(f"/files/upload/{start.json()['upload_id']}/complete")
    assert complete.status_code == 201
    assert complete.json()["hash"] == empty_hash
    assert (app.state.data_dir / str(device_id) / empty_hash).read_bytes() == b""


def test_upload_hash_mismatch_marks_failed(client, app):
    device_id = register(client)
    claimed_hash = sha256(b"expected content")
    data = b"different content!"
    start = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": claimed_hash,
            "original_path": "/DCIM/bad.jpg",
            "size": len(data),
            "mime_type": "image/jpeg",
            "chunk_size": 4,
        },
    )
    upload_id = start.json()["upload_id"]
    for index in range(start.json()["total_chunks"]):
        chunk = data[index * 4 : index * 4 + 4]
        assert (
            client.put(
                f"/files/upload/{upload_id}/chunks/{index}",
                content=chunk,
                headers={"Content-Type": "application/octet-stream"},
            ).status_code
            == 200
        )
    complete = client.post(f"/files/upload/{upload_id}/complete")
    assert complete.status_code == 400
    assert not (app.state.data_dir / str(device_id) / claimed_hash).exists()
    status = client.get(f"/files/upload/{upload_id}")
    assert status.json()["status"] == "failed"
    assert client.get("/library").json()["files"] == []

    # A new upload with the same metadata gets a fresh session.
    retry = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": claimed_hash,
            "original_path": "/DCIM/bad.jpg",
            "size": len(data),
            "mime_type": "image/jpeg",
            "chunk_size": 4,
        },
    )
    assert retry.json()["upload_id"] != upload_id
    assert retry.json()["received_chunks"] == []


def test_upload_chunk_validation(client):
    device_id = register(client)
    data = b"abcdefgh"
    file_hash = sha256(data)
    start = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": file_hash,
            "original_path": "/a.bin",
            "size": len(data),
            "chunk_size": 4,
        },
    ).json()
    upload_id = start["upload_id"]
    assert (
        client.put(
            f"/files/upload/{upload_id}/chunks/5",
            content=b"abcd",
            headers={"Content-Type": "application/octet-stream"},
        ).status_code
        == 400
    )
    assert (
        client.put(
            f"/files/upload/{upload_id}/chunks/-1",
            content=b"abcd",
            headers={"Content-Type": "application/octet-stream"},
        ).status_code
        == 400
    )
    assert client.get("/files/upload/nope").status_code == 404
    assert client.post("/files/upload/nope/complete").status_code == 404
    assert (
        client.put(
            "/files/upload/nope/chunks/0",
            content=b"abcd",
            headers={"Content-Type": "application/octet-stream"},
        ).status_code
        == 404
    )


def test_upload_path_is_metadata_only(client, app):
    device_id = register(client)
    data = b"payload"
    file_hash = sha256(data)
    upload(client, device_id, "../../etc/passwd", data, chunk_size=4)
    blob = app.state.data_dir / str(device_id) / file_hash
    assert blob.is_file()
    assert not (app.state.data_dir.parent / "etc" / "passwd").exists()
    listed = client.get("/library").json()["files"]
    assert listed[0]["original_path"] == "../../etc/passwd"


def test_library_filters(client):
    device_a = register(client, "Phone A")
    device_b = register(client, "Phone B")
    upload(client, device_a, "/DCIM/a.jpg", b"aaaa", chunk_size=2)
    upload(client, device_a, "/DCIM/b.mp4", b"bbbb", mime_type="video/mp4", chunk_size=2)
    upload(client, device_b, "/Music/c.mp3", b"cccc", mime_type="audio/mpeg", chunk_size=2)

    all_files = client.get("/library").json()["files"]
    assert len(all_files) == 3
    assert {f["original_path"] for f in all_files} == {
        "/DCIM/a.jpg",
        "/DCIM/b.mp4",
        "/Music/c.mp3",
    }
    names = {f["original_path"]: f["device_name"] for f in all_files}
    assert names["/DCIM/a.jpg"] == "Phone A"

    only_a = client.get(f"/library?device_id={device_a}").json()["files"]
    assert {f["original_path"] for f in only_a} == {"/DCIM/a.jpg", "/DCIM/b.mp4"}

    future = client.get("/library?since=2999-01-01").json()["files"]
    assert future == []
    past = client.get("/library?since=2000-01-01").json()["files"]
    assert len(past) == 3
    assert client.get("/library?since=not-a-date").status_code == 422

    search = client.get("/library?q=mp4").json()["files"]
    assert [f["original_path"] for f in search] == ["/DCIM/b.mp4"]


def test_dedup_reports_unknown_after_pc_delete(client, app):
    device_id = register(client)
    data = b"content"
    file_payload = upload(client, device_id, "/DCIM/pic.jpg", data, chunk_size=4)
    file_hash = sha256(data)
    assert (
        client.post(
            "/files/check", json={"device_id": device_id, "hash": file_hash}
        ).json()
        == {"known": True}
    )
    assert client.delete(f"/files/{file_payload['id']}").status_code == 204
    assert not (app.state.data_dir / str(device_id) / file_hash).exists()
    assert (
        client.post(
            "/files/check", json={"device_id": device_id, "hash": file_hash}
        ).json()
        == {"known": False}
    )


def test_upload_requires_active_device(client):
    device_id = register(client)
    assert client.post("/devices/" + str(device_id) + "/commands", json={"type": "forget"}).status_code == 201
    data = b"abc"
    start = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": sha256(data),
            "original_path": "/x",
            "size": 3,
            "chunk_size": 4,
        },
    )
    assert start.status_code == 403
