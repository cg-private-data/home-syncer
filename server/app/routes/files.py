import mimetypes
from pathlib import Path

from fastapi import APIRouter, Depends, Query, Request, Response
from fastapi.responses import FileResponse
from sqlalchemy.orm import Session

from .. import formatting, services
from ..schemas import CheckRequest, UploadInitRequest
from .deps import get_data_dir, get_db
from .web import render_versions_page, wants_html

router = APIRouter(tags=["files"])


@router.post("/files/check")
def check_file(
    payload: CheckRequest,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    return services.check_file(session, data_dir, payload.device_id, payload.hash)


@router.post("/files/upload")
def start_upload(
    payload: UploadInitRequest,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    return services.start_upload(session, data_dir, payload.model_dump())


@router.get("/files/upload/{upload_id}")
def upload_status(
    upload_id: str,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    return services.get_upload_status(session, data_dir, upload_id)


@router.put("/files/upload/{upload_id}/chunks/{index}")
async def put_chunk(
    upload_id: str,
    index: int,
    request: Request,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    data = await request.body()
    return services.put_chunk(session, data_dir, upload_id, index, data)


@router.post("/files/upload/{upload_id}/complete")
def complete_upload(
    upload_id: str,
    response: Response,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    file_payload, created = services.complete_upload(session, data_dir, upload_id)
    response.status_code = 201 if created else 200
    return file_payload


@router.get("/library")
def library(
    device_id: int | None = Query(default=None),
    since: str | None = Query(default=None),
    q: str | None = Query(default=None),
    session: Session = Depends(get_db),
):
    return {
        "files": services.list_library(
            session, device_id=device_id, since=since, q=q
        )
    }


def _inline_safe(mime_type: str | None) -> bool:
    mime = (mime_type or "").split(";", 1)[0].strip().lower()
    if mime == "image/svg+xml":
        return False
    return mime.startswith(("image/", "video/", "audio/", "application/pdf"))


@router.get("/files/{file_id}/download")
def download_file(
    file_id: int,
    download: bool = Query(default=False),
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    file, path = services.get_file_for_download(session, data_dir, file_id)
    media_type = (
        file.mime_type
        or mimetypes.guess_type(file.original_path)[0]
        or "application/octet-stream"
    )
    inline = not download and _inline_safe(media_type)
    filename = formatting.basename(file.original_path) or f"file-{file.id}"
    return FileResponse(
        path,
        media_type=media_type,
        filename=filename,
        content_disposition_type="inline" if inline else "attachment",
        headers={"X-Content-Type-Options": "nosniff"},
    )


@router.get("/files/{file_id}/versions")
def file_versions(file_id: int, request: Request, session: Session = Depends(get_db)):
    if wants_html(request):
        return render_versions_page(request, session, file_id)
    return services.get_versions(session, file_id)


@router.delete("/files/{file_id}/versions")
def delete_file_versions(
    file_id: int,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    result = services.delete_file_versions(session, data_dir, file_id)
    stats = result.pop("stats")
    latest_files = services.list_library(session)
    latest_at = latest_files[0]["created_at"] if latest_files else None
    return {
        **result,
        "stats": {
            **stats,
            "all_count": stats["total_files"],
            "total_bytes_label": formatting.filesize(stats["total_bytes"]),
            "latest_at_label": formatting.humanize(latest_at) if latest_at else "Not yet",
        },
    }


@router.post("/files/{file_id}/restore")
def restore_file(
    file_id: int,
    response: Response,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    payload, created = services.restore_file(session, data_dir, file_id)
    response.status_code = 201 if created else 200
    return payload


@router.delete("/files/{file_id}", status_code=204)
def delete_file(
    file_id: int,
    session: Session = Depends(get_db),
    data_dir: Path = Depends(get_data_dir),
):
    services.delete_file(session, data_dir, file_id)
    return Response(status_code=204)
