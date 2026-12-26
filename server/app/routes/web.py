from datetime import timedelta
from pathlib import Path
from urllib.parse import urlencode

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
VALID_SORTS = {"newest", "oldest", "largest", "smallest", "name"}
SORT_OPTIONS = [
    ("newest", "Newest first"),
    ("oldest", "Oldest first"),
    ("largest", "Largest first"),
    ("smallest", "Smallest first"),
    ("name", "Name (A–Z)"),
]
VALID_VIEWS = {"grid", "list"}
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


def _sort_files(files: list[dict], sort_value: str) -> list[dict]:
    if sort_value == "oldest":
        return sorted(files, key=lambda f: (f["created_at"], f["id"]))
    if sort_value == "largest":
        return sorted(files, key=lambda f: (-f["size"], -f["id"]))
    if sort_value == "smallest":
        return sorted(files, key=lambda f: (f["size"], -f["id"]))
    if sort_value == "name":
        return sorted(
            files,
            key=lambda f: (
                formatting.basename(f["original_path"]).casefold(),
                f["original_path"].casefold(),
                -f["id"],
            ),
        )
    return sorted(files, key=lambda f: (f["created_at"], f["id"]), reverse=True)


@router.get("/", response_class=HTMLResponse)
def library_page(
    request: Request,
    device_id: str | None = Query(default=None),
    range_: str = Query(default="all", alias="range"),
    q: str = Query(default=""),
    sort: str = Query(default="newest"),
    view: str = Query(default="grid"),
    session: Session = Depends(get_db),
):
    if device_id is None or not device_id.strip():
        device_filter = None
    else:
        try:
            device_filter = int(device_id)
        except ValueError as exc:
            raise HTTPException(
                status_code=422, detail="device_id must be an integer"
            ) from exc
    safe_range = range_ if range_ in VALID_RANGES else "all"
    safe_sort = sort if sort in VALID_SORTS else "newest"
    safe_view = view if view in VALID_VIEWS else "grid"
    since = _since_for_range(safe_range)
    all_files = services.list_library(session)
    has_query = bool(q and q.strip())
    if device_filter is None and since is None and not has_query:
        files = list(all_files)
    else:
        try:
            files = services.list_library(
                session, device_id=device_filter, since=since, q=q or None
            )
        except services.ServiceError as exc:
            raise HTTPException(status_code=exc.status_code, detail=exc.detail) from exc
    files = _sort_files(files, safe_sort)
    devices = services.list_devices(session)
    stats = services.library_stats(session)
    latest_at = all_files[0]["created_at"] if all_files else None
    filters_active = has_query or device_filter is not None or safe_range != "all"

    def list_url(**overrides) -> str:
        params = {
            "q": q,
            "device_id": device_filter,
            "range": safe_range,
            "sort": safe_sort,
            "view": safe_view,
        }
        for key, value in overrides.items():
            if key in params:
                params[key] = value
        defaults = {
            "q": "",
            "device_id": None,
            "range": "all",
            "sort": "newest",
            "view": "grid",
        }
        pairs = []
        for key in ("q", "device_id", "range", "sort", "view"):
            value = params[key]
            if value is None or value == "" or value == defaults[key]:
                continue
            pairs.append((key, str(value)))
        return "/" + (f"?{urlencode(pairs)}" if pairs else "")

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
            "device_id": device_filter,
            "range_": safe_range,
            "q": q,
            "sort": safe_sort,
            "sort_options": SORT_OPTIONS,
            "view": safe_view,
            "filters_active": filters_active,
            "list_url": list_url,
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
    library_files = services.list_library(session)
    now = utcnow()
    devices_view = []
    for device in devices:
        item = dict(device)
        item["status"], item["status_label"] = _device_status(item, now)
        item["remote_actions"] = services.recent_remote_actions(session, device["id"])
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
            "library_files": library_files,
            "notice": notice.strip()[:200],
        },
    )
