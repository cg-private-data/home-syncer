from datetime import datetime, timezone


def utcnow() -> datetime:
    """Naive UTC timestamp, used consistently for every DateTime column."""
    return datetime.now(timezone.utc).replace(tzinfo=None)


def iso(dt: datetime | None) -> str | None:
    if dt is None:
        return None
    return dt.isoformat() + "Z"


def parse_utc(value: str) -> datetime:
    """Parse an ISO date or datetime into naive UTC. Raises ValueError."""
    raw = value.strip()
    if not raw:
        raise ValueError("empty timestamp")
    dt = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    if dt.tzinfo is not None:
        dt = dt.astimezone(timezone.utc).replace(tzinfo=None)
    return dt
