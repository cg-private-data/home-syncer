from datetime import datetime, timezone

from .timeutil import parse_utc


def _to_local(value) -> datetime | None:
    if value is None:
        return None
    if isinstance(value, str):
        dt = parse_utc(value)
    else:
        dt = value
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone()


def humanize(value) -> str:
    dt = _to_local(value)
    if dt is None:
        return "Never"
    now = datetime.now(dt.tzinfo)
    seconds = max(0, int((now - dt).total_seconds()))
    if seconds < 60:
        return "just now" if seconds < 10 else f"{seconds} seconds ago"
    minutes = seconds // 60
    if minutes < 60:
        return f"{minutes} minute{'' if minutes == 1 else 's'} ago"
    hours = minutes // 60
    if hours < 24:
        return f"{hours} hour{'' if hours == 1 else 's'} ago"
    if hours < 48:
        return "Yesterday"
    days = hours // 24
    if days < 30:
        return f"{days} days ago"
    return f"{dt.strftime('%b')} {dt.day}, {dt.year}"


def saved_at(value) -> str:
    dt = _to_local(value)
    if dt is None:
        return "Never"
    now = datetime.now(dt.tzinfo)
    day_diff = (now.date() - dt.date()).days
    if day_diff <= 0:
        day_text = "Today"
    elif day_diff == 1:
        day_text = "Yesterday"
    else:
        day_text = f"{day_diff} days ago"
    time_text = dt.strftime("%I:%M %p").lstrip("0")
    return f"{day_text}, {time_text}"


def filesize(value) -> str:
    try:
        size = float(value or 0)
    except (TypeError, ValueError):
        return "0 B"
    if size < 1024:
        return f"{int(size)} B"
    units = ["KB", "MB", "GB", "TB"]
    amount = size
    unit = "B"
    for unit in units:
        amount /= 1024.0
        if amount < 1024 or unit == units[-1]:
            break
    if amount >= 100:
        return f"{amount:.0f} {unit}"
    if amount >= 10:
        text = f"{amount:.1f}".rstrip("0").rstrip(".")
        return f"{text} {unit}"
    return f"{amount:.1f} {unit}"


def short_hash(value: str) -> str:
    if not value:
        return ""
    return f"{value[:8]}…"


def basename(value: str) -> str:
    if not value:
        return ""
    cleaned = value.replace("\\", "/").rstrip("/")
    return cleaned.rsplit("/", 1)[-1] or cleaned


IMAGE_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".heif", ".bmp"}
VIDEO_EXT = {".mp4", ".mkv", ".mov", ".webm", ".avi", ".3gp", ".m4v"}
AUDIO_EXT = {".mp3", ".m4a", ".aac", ".ogg", ".wav", ".flac", ".opus", ".amr"}


def media_kind(mime_type: str | None, path: str | None = None) -> str:
    mime = (mime_type or "").lower()
    if mime.startswith("image/"):
        return "photo"
    if mime.startswith("video/"):
        return "video"
    if mime.startswith("audio/"):
        return "audio"
    lower_path = (path or "").lower()
    for ext in IMAGE_EXT:
        if lower_path.endswith(ext):
            return "photo"
    for ext in VIDEO_EXT:
        if lower_path.endswith(ext):
            return "video"
    for ext in AUDIO_EXT:
        if lower_path.endswith(ext):
            return "audio"
    return "file"


def media_label(file: dict) -> str:
    kind = media_kind(file.get("mime_type"), file.get("original_path"))
    return {"photo": "Photo", "video": "Video", "audio": "Audio"}.get(kind, "File")
