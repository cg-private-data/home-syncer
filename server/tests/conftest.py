import hashlib

import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app


@pytest.fixture
def app(tmp_path):
    settings = Settings(
        _env_file=None,
        data_dir=tmp_path / "data",
        db_path=tmp_path / "home_syncer.db",
    )
    return create_app(settings)


@pytest.fixture
def client(app):
    with TestClient(app) as test_client:
        yield test_client


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def register(client, name="Test phone") -> int:
    response = client.post("/devices/register", json={"name": name})
    assert response.status_code == 201, response.text
    return response.json()["id"]


def upload(
    client,
    device_id: int,
    path: str,
    data: bytes,
    *,
    mime_type: str | None = "image/jpeg",
    chunk_size: int = 4,
    send_chunks: list[int] | None = None,
) -> dict:
    file_hash = sha256(data)
    start = client.post(
        "/files/upload",
        json={
            "device_id": device_id,
            "hash": file_hash,
            "original_path": path,
            "size": len(data),
            "mime_type": mime_type,
            "chunk_size": chunk_size,
        },
    )
    assert start.status_code == 200, start.text
    session = start.json()
    total = session["total_chunks"]
    indices = list(range(total)) if send_chunks is None else send_chunks
    for index in indices:
        start_offset = index * chunk_size
        chunk = data[start_offset : start_offset + chunk_size]
        put = client.put(
            f"/files/upload/{session['upload_id']}/chunks/{index}",
            content=chunk,
            headers={"Content-Type": "application/octet-stream"},
        )
        assert put.status_code == 200, put.text
    if send_chunks is not None:
        return {"upload_id": session["upload_id"], "session": session}
    complete = client.post(f"/files/upload/{session['upload_id']}/complete")
    assert complete.status_code in (200, 201), complete.text
    return complete.json()
