import hashlib
import os
import shutil
import uuid
from pathlib import Path


class HashMismatch(Exception):
    pass


class SizeMismatch(Exception):
    pass


def blob_path(data_dir: Path, device_id: int, file_hash: str) -> Path:
    return data_dir / str(device_id) / file_hash


def upload_chunks_dir(data_dir: Path, upload_id: str) -> Path:
    return data_dir / ".uploads" / upload_id


def chunk_path(chunks_dir: Path, index: int) -> Path:
    return chunks_dir / f"{index}.part"


def write_chunk_atomic(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f".{path.name}.{uuid.uuid4().hex}.tmp")
    try:
        with open(tmp, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


def missing_chunks(chunks_dir: Path, total_chunks: int) -> list[int]:
    return [i for i in range(total_chunks) if not chunk_path(chunks_dir, i).is_file()]


def received_chunks(chunks_dir: Path, total_chunks: int) -> list[int]:
    return [i for i in range(total_chunks) if chunk_path(chunks_dir, i).is_file()]


def assemble_blob(
    chunks_dir: Path,
    total_chunks: int,
    expected_hash: str,
    expected_size: int,
    dest: Path,
) -> None:
    """Concatenate chunks in order, verify length and SHA-256, then move atomically."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_name(f".{dest.name}.{uuid.uuid4().hex}.tmp")
    digest = hashlib.sha256()
    written = 0
    try:
        with open(tmp, "wb") as out:
            for index in range(total_chunks):
                with open(chunk_path(chunks_dir, index), "rb") as part:
                    while True:
                        block = part.read(1024 * 1024)
                        if not block:
                            break
                        digest.update(block)
                        out.write(block)
                        written += len(block)
            out.flush()
            os.fsync(out.fileno())
        if written != expected_size:
            raise SizeMismatch(f"expected {expected_size} bytes, assembled {written}")
        if digest.hexdigest() != expected_hash:
            raise HashMismatch("assembled content does not match hash")
        if dest.exists():
            tmp.unlink(missing_ok=True)
        else:
            os.replace(tmp, dest)
    except Exception:
        tmp.unlink(missing_ok=True)
        raise


def remove_chunks_dir(chunks_dir: Path) -> None:
    shutil.rmtree(chunks_dir, ignore_errors=True)


def delete_blob(data_dir: Path, device_id: int, file_hash: str) -> None:
    blob_path(data_dir, device_id, file_hash).unlink(missing_ok=True)
