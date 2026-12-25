from datetime import timedelta
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from fastapi.responses import HTMLResponse
from fastapi.templating import Jinja2Templates
from sqlalchemy.orm import Session

from .. import formatting, services
from ..timeutil import parse_utc, utcnow
from .deps import get_db

router = APIRouter(tags=["web"])

templates = Jinja2Templates(
    directory=str(Path(__file__).resolve().parent.parent / "templates")
)
templates.env.filters.update(
    humanize=formatting.humanize,
    saved_at=formatting.saved_at,
    filesize=formatting.filesize,
    short_hash=formatting.short_hash,
    basename=formatting.basename,
    media_label=formatting.media_label,
)

VALID_RANGES = {"all", "today", "7d", "30d"}
ONLINE_WINDOW_SECONDS = 300


def wants_html(request: Request) -> bool:
    accept = request.headers.get("accept", "")
    return "text/html" in accept.lower()


def _since_for_range(range_value: str) -> str | None:
    now = utcnow()
    if range_value == "today":
        return now.replace(hour=0, minute=0, second=0, microsecond=0).isoformat()
    if range_value == "7d":
        return (now - timedelta(days=7)).isoformat()
    if range_value == "30d":
        return (now - timedelta(days=30)).isoformat()
    return None


@router.get("/", response_class=HTMLResponse)
def library_page(
    request: Request,
    device_id: int | None = Query(default=None),
    range_: str = Query(default="all", alias="range"),
    q: str = Query(default=""),
    session: Session = Depends(get_db),
):
    safe_range = range_ if range_ in VALID_RANGES else "all"
    since = _since_for_range(safe_range)
    all_files = services.list_library(session)
    has_query = bool(q and q.strip())
    if device_id is None and since is None and not has_query:
        files = all_files
    else:
        try:
            files = services.list_library(
                session, device_id=device_id, since=since, q=q or None
            )
        except services.ServiceError as exc:
            raise HTTPException(status_code=exc.status_code, detail=exc.detail) from exc
    devices = services.list_devices(session)
    stats = services.library_stats(session)
    latest_at = all_files[0]["created_at"] if all_files else None
    filters_active = has_query or device_id is not None or safe_range != "all"
    return templates.TemplateResponse(
        request,
        "library.html",
        {
            "active": "library",
            "files": files,
            "all_count": len(all_files),
            "devices": devices,
            "stats": stats,
            "latest_at": latest_at,
            "device_id": device_id,
            "range_": safe_range,
            "q": q,
            "filters_active": filters_active,
        },
    )


@router.get("/versions", response_class=HTMLResponse)
def versions_index_page(request: Request, session: Session = Depends(get_db)):
    files = [
        f for f in services.list_library(session) if f.get("version_count", 1) > 1
    ]
    return templates.TemplateResponse(
        request,
        "versions_index.html",
        {"active": "versions", "files": files},
    )


def render_versions_page(request: Request, session: Session, file_id: int):
    try:
        payload = services.get_versions(session, file_id)
    except services.ServiceError as exc:
        raise HTTPException(status_code=exc.status_code, detail=exc.detail) from exc
    total = payload["version_count"]
    versions_view = []
    for index, version in enumerate(payload["versions"]):
        item = dict(version)
        item["label"] = total - index
        item["is_original"] = item["label"] == 1
        versions_view.append(item)
    current = versions_view[0] if versions_view else None
    return templates.TemplateResponse(
        request,
        "versions.html",
        {
            "active": "versions",
            "versions": payload,
            "versions_view": versions_view,
            "current": current,
        },
    )


def _device_status(device: dict, now) -> tuple[str, str]:
    if device["paused"]:
        return "paused", "Paused"
    last_seen = device.get("last_seen_at")
    if not last_seen:
        return "never", "Never seen"
    try:
        elapsed = (now - parse_utc(last_seen)).total_seconds()
    except ValueError:
        return "never", "Never seen"
    if elapsed <= ONLINE_WINDOW_SECONDS:
        return "online", "Online"
    return "idle", "Idle"


def render_devices_page(request: Request, session: Session, notice: str | None = None):
    devices = services.list_devices(session)
    now = utcnow()
    devices_view = []
    for device in devices:
        item = dict(device)
        item["status"], item["status_label"] = _device_status(item, now)
        devices_view.append(item)
    if notice is None:
        notice = request.query_params.get("notice", "")
    return templates.TemplateResponse(
        request,
        "devices.html",
        {
            "active": "devices",
            "devices": devices,
            "devices_view": devices_view,
            "notice": notice.strip()[:200],
        },
    )
