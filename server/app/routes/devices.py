from fastapi import APIRouter, Depends, Request
from sqlalchemy.orm import Session

from .. import services
from ..schemas import CheckinRequest, CommandCreate, RegisterRequest, SyncRulesUpdate
from .deps import get_db
from .web import render_devices_page, wants_html

router = APIRouter(prefix="/devices", tags=["devices"])


@router.post("/register", status_code=201)
def register(payload: RegisterRequest, session: Session = Depends(get_db)):
    return services.register_device(session, payload.name)


@router.get("")
def list_devices(request: Request, session: Session = Depends(get_db)):
    if wants_html(request):
        return render_devices_page(request, session)
    return services.list_devices(session)


@router.post("/{device_id}/checkin")
def checkin(device_id: int, payload: CheckinRequest, session: Session = Depends(get_db)):
    return services.checkin(session, device_id, payload.model_dump())


@router.patch("/{device_id}/sync-rules")
def update_sync_rules(
    device_id: int, payload: SyncRulesUpdate, session: Session = Depends(get_db)
):
    return services.set_sync_rules(
        session, device_id, payload.model_dump(exclude_none=True)
    )


@router.post("/{device_id}/commands", status_code=201)
def create_command(
    device_id: int, payload: CommandCreate, session: Session = Depends(get_db)
):
    return services.queue_command(session, device_id, payload.type)


@router.get("/{device_id}/commands/pending")
def get_pending_commands(device_id: int, session: Session = Depends(get_db)):
    return services.pending_commands(session, device_id)


@router.post("/{device_id}/commands/{command_id}/ack")
def ack_command(device_id: int, command_id: int, session: Session = Depends(get_db)):
    return services.ack_command(session, device_id, command_id)
