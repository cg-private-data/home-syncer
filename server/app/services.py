import json
import logging
from collections import Counter
from datetime import timedelta
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from . import storage
from .models import (
    Command,
    Device,
    DeviceSyncRule,
    FileRecord,
    RemoteAction,
    UploadSession,
)
from .timeutil import iso, parse_utc, utcnow

logger = logging.getLogger("home_syncer")

MEDIA_TYPES = ("photo", "video", "audio")
COMMAND_TYPES = ("rescan", "pause", "resume", "unhide", "forget")
REMOTE_ACTION_TTL = timedelta(hours=24)
REMOTE_ACTION_TYPES = (
    "open_url",
    "launch_app",
    "share_text",
    "compose_message",
    "open_file",
)


class ServiceError(Exception):
    def __init__(self, status_code: int, detail):
        self.status_code = status_code
        self.detail = detail
        super().__init__(str(detail))


def log_event(event: str, **fields) -> None:
    parts = [f"event={event}"]
    for key, value in fields.items():
        if isinstance(value, str):
            parts.append(f"{key}={json.dumps(value)}")
        elif value is None:
            parts.append(f"{key}=null")
        else:
            parts.append(f"{key}={value}")
    logger.info(" ".join(parts))


def serialize_file(
    file: FileRecord,
    *,
    device_name: str | None = None,
    is_current: bool | None = None,
    version_count: int | None = None,
) -> dict:
    data = {
        "id": file.id,
        "device_id": file.device_id,
        "hash": file.hash,
        "original_path": file.original_path,
        "size": file.size,
        "mime_type": file.mime_type,
        "created_at": iso(file.created_at),
        "version_of": file.version_of,
    }
    if device_name is not None:
        data["device_name"] = device_name
    if is_current is not None:
        data["is_current"] = is_current
    if version_count is not None:
        data["version_count"] = version_count
    return data


def serialize_command(command: Command) -> dict:
    return {
        "id": command.id,
        "device_id": command.device_id,
        "type": command.type,
        "status": command.status,
        "created_at": iso(command.created_at),
        "acknowledged_at": iso(command.acknowledged_at),
    }


def serialize_device(device: Device, rules: dict[str, bool], storage_used: int) -> dict:
    return {
        "id": device.id,
        "name": device.name,
        "server_registered_at": iso(device.server_registered_at),
        "last_seen_at": iso(device.last_seen_at),
        "paused": device.paused,
        "hidden_icon": device.hidden_icon,
        "revoked": device.revoked_at is not None,
        "sync_rules": rules,
        "storage_used": storage_used,
    }


def get_device(session: Session, device_id: int, *, allow_revoked: bool = False) -> Device:
    device = session.get(Device, device_id)
    if device is None:
        raise ServiceError(404, "device not found")
    if device.revoked_at is not None and not allow_revoked:
        raise ServiceError(403, "device has been forgotten")
    return device


def rules_map(session: Session, device_id: int) -> dict[str, bool]:
    rows = session.scalars(
        select(DeviceSyncRule).where(DeviceSyncRule.device_id == device_id)
    ).all()
    by_type = {row.media_type: row.enabled for row in rows}
    return {media_type: by_type.get(media_type, True) for media_type in MEDIA_TYPES}


def ensure_rules(session: Session, device_id: int) -> dict[str, DeviceSyncRule]:
    rows = session.scalars(
        select(DeviceSyncRule).where(DeviceSyncRule.device_id == device_id)
    ).all()
    by_type = {row.media_type: row for row in rows}
    for media_type in MEDIA_TYPES:
        if media_type not in by_type:
            row = DeviceSyncRule(device_id=device_id, media_type=media_type, enabled=True)
            session.add(row)
            by_type[media_type] = row
    return by_type


def device_storage_used(session: Session, device_id: int) -> int:
    rows = session.execute(
        select(FileRecord.hash, func.max(FileRecord.size))
        .where(FileRecord.device_id == device_id)
        .group_by(FileRecord.hash)
    ).all()
    return int(sum(size or 0 for _, size in rows))


# --- Devices -----------------------------------------------------------------


def register_device(session: Session, name: str) -> dict:
    now = utcnow()
    device = Device(
        name=name,
        server_registered_at=now,
        last_seen_at=None,
        paused=False,
        hidden_icon=False,
    )
    session.add(device)
    session.flush()
    for media_type in MEDIA_TYPES:
        session.add(
            DeviceSyncRule(device_id=device.id, media_type=media_type, enabled=True)
        )
    session.commit()
    session.refresh(device)
    log_event("device_registered", device_id=device.id, name=device.name)
    return serialize_device(device, {t: True for t in MEDIA_TYPES}, 0)


def list_devices(session: Session) -> list[dict]:
    devices = session.scalars(
        select(Device).where(Device.revoked_at.is_(None)).order_by(Device.id)
    ).all()
    result = []
    for device in devices:
        result.append(
            serialize_device(
                device,
                rules_map(session, device.id),
                device_storage_used(session, device.id),
            )
        )
    return result


def set_sync_rules(session: Session, device_id: int, values: dict[str, bool]) -> dict:
    device = get_device(session, device_id)
    if not values:
        raise ServiceError(400, "no sync rules supplied")
    rules = ensure_rules(session, device_id)
    for media_type, enabled in values.items():
        if media_type not in MEDIA_TYPES:
            raise ServiceError(400, f"unknown media type: {media_type}")
        rules[media_type].enabled = bool(enabled)
    session.commit()
    log_event("sync_rules_updated", device_id=device.id, rules=values)
    return serialize_device(device, rules_map(session, device_id), device_storage_used(session, device_id))


def checkin(session: Session, device_id: int, values: dict) -> dict:
    device = get_device(session, device_id)
    if values.get("hidden_icon") is not None:
        device.hidden_icon = bool(values["hidden_icon"])
    if values.get("paused") is not None:
        device.paused = bool(values["paused"])
    device.last_seen_at = utcnow()
    session.commit()
    session.refresh(device)
    pending = session.scalars(
        select(Command)
        .where(Command.device_id == device.id, Command.status == "pending")
        .order_by(Command.id)
    ).all()
    expire_remote_actions(session, device.id)
    actions = session.scalars(
        select(RemoteAction)
        .where(RemoteAction.device_id == device.id, RemoteAction.status == "pending")
        .order_by(RemoteAction.id)
    ).all()
    serialized_actions = []
    for action in actions:
        serialized = serialize_remote_action(action, include_payload=True)
        if action.type == "open_file" and serialized.get("payload") is not None:
            file = session.get(FileRecord, serialized["payload"]["file_id"])
            if file is not None:
                serialized["payload"].update(
                    file_name=file.original_path.replace("\\", "/").rsplit("/", 1)[-1],
                    mime_type=file.mime_type,
                    size=file.size,
                )
        serialized_actions.append(serialized)
    rules = rules_map(session, device.id)
    return {
        "device": serialize_device(device, rules, device_storage_used(session, device.id)),
        "sync_rules": rules,
        "commands": [serialize_command(c) for c in pending],
        "actions": serialized_actions,
    }


# --- Commands ----------------------------------------------------------------


def queue_command(session: Session, device_id: int, command_type: str) -> dict:
    device = get_device(session, device_id)
    if command_type not in COMMAND_TYPES:
        raise ServiceError(400, f"unknown command: {command_type}")
    now = utcnow()

    if command_type == "forget":
        session.execute(
            update(Command)
            .where(Command.device_id == device.id, Command.status == "pending")
            .values(status="done", acknowledged_at=now)
        )
        session.execute(
            update(RemoteAction)
            .where(
                RemoteAction.device_id == device.id,
                RemoteAction.status.in_(("pending", "blocked")),
            )
            .values(
                status="failed",
                payload_json=None,
                result="device forgotten",
                completed_at=now,
            )
        )
        device.revoked_at = now
        command = Command(
            device_id=device.id,
            type=command_type,
            status="done",
            created_at=now,
            acknowledged_at=now,
        )
        session.add(command)
        session.commit()
        session.refresh(command)
        log_event("device_forgotten", device_id=device.id, command_id=command.id)
        return serialize_command(command)

    if command_type == "pause":
        device.paused = True
    elif command_type == "resume":
        device.paused = False
    elif command_type == "unhide":
        device.hidden_icon = False

    command = Command(
        device_id=device.id, type=command_type, status="pending", created_at=now
    )
    session.add(command)
    session.commit()
    session.refresh(command)
    log_event(
        "command_queued",
        command_id=command.id,
        device_id=device.id,
        type=command_type,
    )
    return serialize_command(command)


def pending_commands(session: Session, device_id: int) -> list[dict]:
    get_device(session, device_id)
    commands = session.scalars(
        select(Command)
        .where(Command.device_id == device_id, Command.status == "pending")
        .order_by(Command.id)
    ).all()
    return [serialize_command(c) for c in commands]


def ack_command(session: Session, device_id: int, command_id: int) -> dict:
    device = get_device(session, device_id)
    command = session.get(Command, command_id)
    if command is None or command.device_id != device.id:
        raise ServiceError(404, "command not found")
    if command.status != "done":
        now = utcnow()
        command.status = "done"
        command.acknowledged_at = now
        # Re-apply authoritative server-side effects in case state reports raced.
        if command.type == "pause":
            device.paused = True
        elif command.type == "resume":
            device.paused = False
        elif command.type == "unhide":
            device.hidden_icon = False
        session.commit()
        session.refresh(command)
        log_event(
            "command_acked",
            command_id=command.id,
            device_id=device.id,
            type=command.type,
        )
    return serialize_command(command)


# --- Remote actions -----------------------------------------------------------


def serialize_remote_action(action: RemoteAction, *, include_payload: bool = False) -> dict:
    data = {
        "id": action.id,
        "device_id": action.device_id,
        "type": action.type,
        "status": action.status,
        "result": action.result,
        "created_at": iso(action.created_at),
        "expires_at": iso(action.expires_at),
        "completed_at": iso(action.completed_at),
    }
    if include_payload and action.payload_json is not None:
        data["payload"] = json.loads(action.payload_json)
    return data


def _validate_remote_action_payload(action_type: str, payload: dict) -> dict:
    fields = {
        "open_url": {"url"},
        "launch_app": set(),
        "share_text": {"text"},
        "compose_message": {"recipient", "text"},
        "open_file": {"file_id"},
    }
    if action_type not in REMOTE_ACTION_TYPES:
        raise ServiceError(422, "unknown remote action")
    if set(payload) != fields[action_type]:
        raise ServiceError(422, "invalid payload fields for remote action")

    if action_type == "open_url":
        url = payload["url"]
        if not isinstance(url, str) or not 1 <= len(url) <= 2048:
            raise ServiceError(422, "url must be 1–2048 characters")
        if any(char.isspace() or ord(char) < 32 for char in url):
            raise ServiceError(422, "url must not contain whitespace or control characters")
        try:
            parsed = urlsplit(url)
            valid_port = parsed.port is None or 1 <= parsed.port <= 65535
        except ValueError:
            valid_port = False
            parsed = None
        if (
            parsed is None
            or parsed.scheme.lower() not in {"http", "https"}
            or not parsed.hostname
            or parsed.username is not None
            or parsed.password is not None
            or not valid_port
        ):
            raise ServiceError(422, "url must be a valid http or https address without credentials")
        return {"url": url}

    if action_type == "launch_app":
        return {}

    if action_type == "share_text":
        text = payload["text"]
        if not isinstance(text, str) or not text.strip() or len(text) > 8192:
            raise ServiceError(422, "text must be 1–8192 characters")
        return {"text": text}

    if action_type == "compose_message":
        recipient = payload["recipient"]
        text = payload["text"]
        recipient_body = (
            recipient[1:]
            if isinstance(recipient, str) and recipient.startswith("+")
            else recipient
        )
        if (
            not isinstance(recipient, str)
            or not 3 <= len(recipient) <= 32
            or not recipient_body
            or any(char not in "0123456789 ()-" for char in recipient_body)
            or sum("0" <= char <= "9" for char in recipient) < 3
        ):
            raise ServiceError(422, "recipient must be a phone number")
        if not isinstance(text, str) or not text.strip() or len(text) > 8192:
            raise ServiceError(422, "text must be 1–8192 characters")
        return {"recipient": recipient, "text": text}

    file_id = payload["file_id"]
    if isinstance(file_id, bool) or not isinstance(file_id, int) or file_id < 1:
        raise ServiceError(422, "file_id must be a positive integer")
    return {"file_id": file_id}


def expire_remote_actions(session: Session, device_id: int) -> None:
    now = utcnow()
    expired = session.scalars(
        select(RemoteAction).where(
            RemoteAction.device_id == device_id,
            RemoteAction.status.in_(("pending", "blocked")),
            RemoteAction.expires_at <= now,
        )
    ).all()
    if not expired:
        return
    for action in expired:
        action.status = "expired"
        action.payload_json = None
        action.result = "expired before execution"
        action.completed_at = now
    session.commit()
    for action in expired:
        log_event("remote_action_expired", action_id=action.id, device_id=device_id)


def queue_remote_action(
    session: Session, device_id: int, action_type: str, payload: dict
) -> dict:
    device = get_device(session, device_id)
    normalized = _validate_remote_action_payload(action_type, payload)
    if action_type == "open_file" and session.get(FileRecord, normalized["file_id"]) is None:
        raise ServiceError(404, "file not found")

    now = utcnow()
    action = RemoteAction(
        device_id=device.id,
        type=action_type,
        payload_json=json.dumps(normalized, separators=(",", ":")),
        status="pending",
        created_at=now,
        expires_at=now + REMOTE_ACTION_TTL,
    )
    session.add(action)
    session.commit()
    session.refresh(action)
    log_event("remote_action_queued", action_id=action.id, device_id=device.id, type=action.type)
    return serialize_remote_action(action)


def recent_remote_actions(session: Session, device_id: int, limit: int = 8) -> list[dict]:
    get_device(session, device_id)
    expire_remote_actions(session, device_id)
    actions = session.scalars(
        select(RemoteAction)
        .where(RemoteAction.device_id == device_id)
        .order_by(RemoteAction.id.desc())
        .limit(limit)
    ).all()
    return [serialize_remote_action(action) for action in reversed(actions)]


def update_remote_action_status(
    session: Session,
    device_id: int,
    action_id: int,
    status: str,
    detail: str | None = None,
) -> dict:
    device = get_device(session, device_id)
    action = session.get(RemoteAction, action_id)
    if action is None or action.device_id != device.id:
        raise ServiceError(404, "remote action not found")
    if status not in {"blocked", "handed_off", "declined", "failed"}:
        raise ServiceError(422, "invalid remote action status")
    if action.status in {"handed_off", "declined", "failed", "expired"}:
        if action.status == status:
            return serialize_remote_action(action)
        raise ServiceError(409, "remote action is already finished")
    if status == "blocked" and action.status not in {"pending", "blocked"}:
        raise ServiceError(409, "remote action cannot be blocked")

    action.status = status
    action.result = detail.strip()[:200] if detail and detail.strip() else status
    if status != "blocked":
        action.payload_json = None
        action.completed_at = utcnow()
    session.commit()
    session.refresh(action)
    log_event(
        "remote_action_updated",
        action_id=action.id,
        device_id=device.id,
        type=action.type,
        status=action.status,
    )
    return serialize_remote_action(action)


def retry_remote_action(session: Session, device_id: int, action_id: int) -> dict:
    device = get_device(session, device_id)
    action = session.get(RemoteAction, action_id)
    if action is None or action.device_id != device.id:
        raise ServiceError(404, "remote action not found")
    expire_remote_actions(session, device_id)
    session.refresh(action)
    if action.status == "pending":
        return serialize_remote_action(action)
    if action.status != "blocked":
        raise ServiceError(409, "only blocked actions can be retried")
    action.status = "pending"
    action.result = None
    session.commit()
    session.refresh(action)
    log_event("remote_action_retried", action_id=action.id, device_id=device.id)
    return serialize_remote_action(action)


# --- Files, dedup, versions ---------------------------------------------------


def check_file(
    session: Session, data_dir: Path, device_id: int, file_hash: str
) -> dict:
    get_device(session, device_id)
    row = session.scalar(
        select(FileRecord.id)
        .where(FileRecord.device_id == device_id, FileRecord.hash == file_hash)
        .limit(1)
    )
    known = row is not None and storage.blob_path(data_dir, device_id, file_hash).is_file()
    if known:
        log_event("dedup_hit", device_id=device_id, hash=file_hash)
    return {"known": known}


def _all_files_with_device(session: Session) -> list[tuple[FileRecord, str]]:
    stmt = (
        select(FileRecord, Device.name)
        .join(Device, FileRecord.device_id == Device.id)
        .order_by(FileRecord.created_at.desc(), FileRecord.id.desc())
    )
    return list(session.execute(stmt).all())


def _parse_since(since: str | None):
    if since is None or not since.strip():
        return None
    try:
        return parse_utc(since)
    except ValueError as exc:
        raise ServiceError(422, f"invalid since value: {exc}") from exc


def list_library(
    session: Session,
    *,
    device_id: int | None = None,
    since: str | None = None,
    q: str | None = None,
) -> list[dict]:
    cutoff = _parse_since(since)
    rows = _all_files_with_device(session)
    counts = Counter((f.device_id, f.original_path) for f, _ in rows)
    current: dict[tuple[int, str], int] = {}
    for f, _ in rows:
        key = (f.device_id, f.original_path)
        if f.id > current.get(key, -1):
            current[key] = f.id
    current_ids = set(current.values())

    result = []
    needle = q.lower().strip() if q else ""
    for f, device_name in rows:
        if f.id not in current_ids:
            continue
        if device_id is not None and f.device_id != device_id:
            continue
        if cutoff is not None and f.created_at < cutoff:
            continue
        if needle and needle not in f.original_path.lower():
            continue
        result.append(
            serialize_file(
                f,
                device_name=device_name,
                is_current=True,
                version_count=counts[(f.device_id, f.original_path)],
            )
        )
    return result


def library_stats(session: Session) -> dict:
    rows = _all_files_with_device(session)
    logical = {(f.device_id, f.original_path) for f, _ in rows}
    blobs: dict[tuple[int, str], int] = {}
    for f, _ in rows:
        blobs[(f.device_id, f.hash)] = max(blobs.get((f.device_id, f.hash), 0), f.size)
    return {"total_files": len(logical), "total_bytes": int(sum(blobs.values()))}


def _load_chain(
    session: Session, file: FileRecord
) -> tuple[list[FileRecord], Device]:
    device = session.get(Device, file.device_id)
    if device is None:
        raise ServiceError(404, "device not found")
    rows = session.scalars(
        select(FileRecord)
        .where(
            FileRecord.device_id == file.device_id,
            FileRecord.original_path == file.original_path,
        )
        .order_by(FileRecord.id)
    ).all()
    by_id = {r.id: r for r in rows}

    root = file
    seen: set[int] = set()
    while root.version_of is not None and root.version_of in by_id:
        if root.id in seen:
            break
        seen.add(root.id)
        root = by_id[root.version_of]

    children: dict[int, list[FileRecord]] = {}
    for r in rows:
        if r.version_of is not None and r.version_of in by_id:
            children.setdefault(r.version_of, []).append(r)

    ordered: list[FileRecord] = []
    queue = [root]
    visited: set[int] = set()
    while queue:
        node = queue.pop(0)
        if node.id in visited:
            continue
        visited.add(node.id)
        ordered.append(node)
        queue.extend(children.get(node.id, []))
    ordered.sort(key=lambda r: r.id)
    return ordered, device


def get_file_for_download(
    session: Session, data_dir: Path, file_id: int
) -> tuple[FileRecord, Path]:
    file = session.get(FileRecord, file_id)
    if file is None:
        raise ServiceError(404, "file not found")
    path = storage.blob_path(data_dir, file.device_id, file.hash)
    if not path.is_file():
        raise ServiceError(404, "the backing file for this version is missing on disk")
    return file, path


def get_versions(session: Session, file_id: int) -> dict:
    file = session.get(FileRecord, file_id)
    if file is None:
        raise ServiceError(404, "file not found")
    ordered, device = _load_chain(session, file)
    current_id = ordered[-1].id
    versions = [
        serialize_file(
            r,
            device_name=device.name,
            is_current=(r.id == current_id),
            version_count=len(ordered),
        )
        for r in reversed(ordered)
    ]
    return {
        "file_id": file.id,
        "device_id": file.device_id,
        "device_name": device.name,
        "original_path": file.original_path,
        "current_version_id": current_id,
        "version_count": len(ordered),
        "versions": versions,
    }


def restore_file(session: Session, data_dir: Path, file_id: int) -> tuple[dict, bool]:
    target = session.get(FileRecord, file_id)
    if target is None:
        raise ServiceError(404, "file not found")
    ordered, device = _load_chain(session, target)
    current = ordered[-1]
    if target.id == current.id:
        return (
            serialize_file(
                target,
                device_name=device.name,
                is_current=True,
                version_count=len(ordered),
            ),
            False,
        )
    if not storage.blob_path(data_dir, target.device_id, target.hash).is_file():
        raise ServiceError(409, "the backing file for this version is missing on disk")
    restored = FileRecord(
        device_id=target.device_id,
        hash=target.hash,
        original_path=target.original_path,
        size=target.size,
        mime_type=target.mime_type,
        created_at=utcnow(),
        version_of=current.id,
    )
    session.add(restored)
    session.commit()
    session.refresh(restored)
    log_event(
        "file_restored",
        file_id=restored.id,
        restored_from=target.id,
        device_id=target.device_id,
        original_path=target.original_path,
        hash=target.hash,
    )
    return (
        serialize_file(
            restored,
            device_name=device.name,
            is_current=True,
            version_count=len(ordered) + 1,
        ),
        True,
    )


def delete_file(session: Session, data_dir: Path, file_id: int) -> None:
    target = session.get(FileRecord, file_id)
    if target is None:
        raise ServiceError(404, "file not found")
    device_id = target.device_id
    file_hash = target.hash
    parent_id = target.version_of

    session.execute(
        update(FileRecord)
        .where(FileRecord.version_of == target.id)
        .values(version_of=parent_id)
    )
    session.execute(
        update(UploadSession)
        .where(UploadSession.file_id == target.id)
        .values(file_id=None)
    )
    session.delete(target)
    session.flush()
    remaining = session.scalar(
        select(func.count())
        .select_from(FileRecord)
        .where(FileRecord.device_id == device_id, FileRecord.hash == file_hash)
    )
    blob_deleted = False
    if not remaining:
        storage.delete_blob(data_dir, device_id, file_hash)
        blob_deleted = True
    session.commit()
    log_event(
        "file_deleted",
        file_id=file_id,
        device_id=device_id,
        hash=file_hash,
        blob_deleted=blob_deleted,
    )


def delete_file_versions(session: Session, data_dir: Path, file_id: int) -> dict:
    """Delete one logical file: every saved version at this path on its device."""
    target = session.get(FileRecord, file_id)
    if target is None:
        raise ServiceError(404, "file not found")
    device_id = target.device_id
    original_path = target.original_path
    rows = session.scalars(
        select(FileRecord)
        .where(
            FileRecord.device_id == device_id,
            FileRecord.original_path == original_path,
        )
        .order_by(FileRecord.id)
    ).all()
    deleted_rows = [(row.id, row.hash) for row in rows]
    ids = [row_id for row_id, _ in deleted_rows]
    hashes = sorted({file_hash for _, file_hash in deleted_rows})

    if ids:
        session.execute(
            update(UploadSession)
            .where(UploadSession.file_id.in_(ids))
            .values(file_id=None)
        )
        # Defensive: never leave a dangling version_of reference to a deleted row.
        session.execute(
            update(FileRecord)
            .where(FileRecord.version_of.in_(ids), FileRecord.id.not_in(ids))
            .values(version_of=None)
        )
        for row in rows:
            session.delete(row)
        session.flush()

    removed_hashes: list[str] = []
    for file_hash in hashes:
        remaining = session.scalar(
            select(func.count())
            .select_from(FileRecord)
            .where(FileRecord.device_id == device_id, FileRecord.hash == file_hash)
        )
        if not remaining:
            storage.delete_blob(data_dir, device_id, file_hash)
            removed_hashes.append(file_hash)
    session.commit()
    for deleted_id, file_hash in deleted_rows:
        log_event(
            "file_deleted",
            file_id=deleted_id,
            device_id=device_id,
            hash=file_hash,
            blob_deleted=file_hash in removed_hashes,
            scope="all_versions",
        )
    return {
        "file_id": file_id,
        "device_id": device_id,
        "original_path": original_path,
        "deleted_count": len(deleted_rows),
        "removed_hashes": removed_hashes,
        "stats": library_stats(session),
    }


# --- Uploads ------------------------------------------------------------------


def _upload_payload(
    data_dir: Path, upload: UploadSession, *, include_status: bool = False
) -> dict:
    payload = {
        "upload_id": upload.id,
        "chunk_size": upload.chunk_size,
        "total_chunks": upload.total_chunks,
        "received_chunks": storage.received_chunks(
            storage.upload_chunks_dir(data_dir, upload.id), upload.total_chunks
        ),
        "size": upload.size,
        "hash": upload.hash,
        "status": upload.status,
    }
    if include_status:
        payload["file_id"] = upload.file_id
    return payload


def start_upload(session: Session, data_dir: Path, values: dict) -> dict:
    device = get_device(session, values["device_id"])
    file_hash = values["hash"]
    original_path = values["original_path"]
    size = values["size"]
    chunk_size = values["chunk_size"]
    total_chunks = (size + chunk_size - 1) // chunk_size if size > 0 else 0

    existing = session.scalar(
        select(UploadSession)
        .where(
            UploadSession.device_id == device.id,
            UploadSession.hash == file_hash,
            UploadSession.original_path == original_path,
            UploadSession.size == size,
            UploadSession.chunk_size == chunk_size,
            UploadSession.status == "active",
        )
        .order_by(UploadSession.created_at.desc())
        .limit(1)
    )
    if existing is not None:
        return _upload_payload(data_dir, existing)

    upload = UploadSession(
        id=uuid4().hex,
        device_id=device.id,
        hash=file_hash,
        original_path=original_path,
        size=size,
        mime_type=values.get("mime_type"),
        chunk_size=chunk_size,
        total_chunks=total_chunks,
        status="active",
        created_at=utcnow(),
    )
    session.add(upload)
    session.commit()
    session.refresh(upload)
    storage.upload_chunks_dir(data_dir, upload.id).mkdir(parents=True, exist_ok=True)
    log_event(
        "upload_started",
        upload_id=upload.id,
        device_id=device.id,
        hash=file_hash,
        size=size,
        total_chunks=total_chunks,
    )
    return _upload_payload(data_dir, upload)


def _get_upload(session: Session, upload_id: str) -> UploadSession:
    upload = session.get(UploadSession, upload_id)
    if upload is None:
        raise ServiceError(404, "upload not found")
    return upload


def get_upload_status(session: Session, data_dir: Path, upload_id: str) -> dict:
    upload = _get_upload(session, upload_id)
    return _upload_payload(data_dir, upload, include_status=True)


def put_chunk(
    session: Session, data_dir: Path, upload_id: str, index: int, data: bytes
) -> dict:
    upload = _get_upload(session, upload_id)
    if upload.status != "active":
        raise ServiceError(409, f"upload is {upload.status}")
    if index < 0 or index >= upload.total_chunks:
        raise ServiceError(
            400, f"chunk index {index} out of range 0..{upload.total_chunks - 1}"
        )
    if index == upload.total_chunks - 1:
        expected = upload.size - index * upload.chunk_size
    else:
        expected = upload.chunk_size
    if len(data) != expected:
        raise ServiceError(
            400, f"chunk {index} must be {expected} bytes, got {len(data)}"
        )
    chunks_dir = storage.upload_chunks_dir(data_dir, upload.id)
    storage.write_chunk_atomic(storage.chunk_path(chunks_dir, index), data)
    return {
        "upload_id": upload.id,
        "index": index,
        "received_chunks": storage.received_chunks(chunks_dir, upload.total_chunks),
    }


def complete_upload(
    session: Session, data_dir: Path, upload_id: str
) -> tuple[dict, bool]:
    upload = _get_upload(session, upload_id)
    if upload.status == "completed":
        if upload.file_id is not None:
            existing = session.get(FileRecord, upload.file_id)
            if existing is not None:
                device = session.get(Device, existing.device_id)
                return (
                    serialize_file(
                        existing,
                        device_name=device.name if device else None,
                        is_current=True,
                    ),
                    False,
                )
        raise ServiceError(409, "upload was completed but the file has since been deleted")
    if upload.status != "active":
        raise ServiceError(409, f"upload is {upload.status}")

    chunks_dir = storage.upload_chunks_dir(data_dir, upload.id)
    missing = storage.missing_chunks(chunks_dir, upload.total_chunks)
    if missing:
        raise ServiceError(409, {"missing_chunks": missing})

    dest = storage.blob_path(data_dir, upload.device_id, upload.hash)
    try:
        storage.assemble_blob(
            chunks_dir,
            upload.total_chunks,
            upload.hash,
            upload.size,
            dest,
        )
    except (storage.HashMismatch, storage.SizeMismatch) as exc:
        upload.status = "failed"
        session.commit()
        storage.remove_chunks_dir(chunks_dir)
        log_event(
            "upload_failed",
            upload_id=upload.id,
            device_id=upload.device_id,
            hash=upload.hash,
            reason=str(exc),
        )
        raise ServiceError(400, "uploaded content does not match hash") from exc

    device = get_device(session, upload.device_id)
    latest = session.scalars(
        select(FileRecord)
        .where(
            FileRecord.device_id == upload.device_id,
            FileRecord.original_path == upload.original_path,
        )
        .order_by(FileRecord.id.desc())
        .limit(1)
    ).first()

    created = False
    if latest is not None and latest.hash == upload.hash:
        file = latest
    else:
        file = FileRecord(
            device_id=upload.device_id,
            hash=upload.hash,
            original_path=upload.original_path,
            size=upload.size,
            mime_type=upload.mime_type,
            created_at=utcnow(),
            version_of=latest.id if latest is not None else None,
        )
        session.add(file)
        session.flush()
        created = True

    upload.status = "completed"
    upload.file_id = file.id
    session.commit()
    session.refresh(file)
    storage.remove_chunks_dir(chunks_dir)
    log_event(
        "upload_complete",
        upload_id=upload.id,
        file_id=file.id,
        device_id=file.device_id,
        hash=file.hash,
        size=file.size,
        version_of=file.version_of,
        new_row=created,
    )
    return (
        serialize_file(
            file,
            device_name=device.name,
            is_current=True,
        ),
        created,
    )
