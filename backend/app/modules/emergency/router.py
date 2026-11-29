import uuid
from datetime import datetime
from typing import Any, Literal

from fastapi import APIRouter, Depends, Header, Query, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.pagination import parse_cursor_datetime
from app.core.permissions import ElderAccessContext, resolve_elder_access
from app.infrastructure.database.models import (
    EmergencyDispatch,
    EmergencyEvent,
    EmergencyTriggerType,
)
from app.infrastructure.database.session import get_db
from app.modules.emergency import service

router = APIRouter(prefix="/elders/{elder_id}/emergency", tags=["Emergency"])


class EmergencyLocation(BaseModel):
    lat: float
    lng: float
    accuracy_meters: float | None = None


class EmergencyTriggerRequest(BaseModel):
    trigger_type: Literal["sos_button", "voice_request", "caretaker_call_request"]
    location: EmergencyLocation | None = None


class EmergencyResolveRequest(BaseModel):
    false_alarm: bool = False
    resolution_note: str | None = None


class EmergencyDispatchResponse(BaseModel):
    channel: str
    escalation_tier: int
    delivery_status: str
    is_live_dispatch: bool = False
    sent_at: datetime | None
    acknowledged_at: datetime | None


class EmergencyEventResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    trigger_type: str
    location: dict[str, Any] | None
    status: str
    acknowledged_by_user_id: uuid.UUID | None
    acknowledged_at: datetime | None
    resolved_at: datetime | None
    dispatches: list[EmergencyDispatchResponse] = []
    created_at: datetime


class EmergencyEventPageResponse(BaseModel):
    items: list[EmergencyEventResponse]
    next_cursor: str | None = None


@router.post(
    "/trigger", response_model=EmergencyEventResponse, status_code=status.HTTP_201_CREATED
)
async def trigger(
    payload: EmergencyTriggerRequest,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> EmergencyEventResponse:
    res = await service.trigger_emergency(
        db,
        access=access,
        trigger_type=EmergencyTriggerType(payload.trigger_type),
        location=payload.location.model_dump() if payload.location else None,
        idempotency_key=idempotency_key,
    )
    return EmergencyEventResponse(**res)


@router.get("/events", response_model=EmergencyEventPageResponse)
async def list_events(
    cursor: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> EmergencyEventPageResponse:
    stmt = (
        select(EmergencyEvent)
        .where(EmergencyEvent.elder_user_id == access.elder_id)
        .order_by(EmergencyEvent.created_at.desc(), EmergencyEvent.id.desc())
        .limit(limit + 1)
    )
    cursor_dt = parse_cursor_datetime(cursor)
    if cursor_dt is not None:
        stmt = stmt.where(EmergencyEvent.created_at < cursor_dt)

    rows = list((await db.execute(stmt)).scalars().all())
    next_cursor = None
    if len(rows) > limit:
        next_cursor = rows[limit - 1].created_at.isoformat()
        rows = rows[:limit]

    items = []
    for ev in rows:
        dispatches = list(
            (
                await db.execute(
                    select(EmergencyDispatch).where(
                        EmergencyDispatch.emergency_event_id == ev.id
                    )
                )
            )
            .scalars()
            .all()
        )
        items.append(EmergencyEventResponse(**service.serialize_emergency(ev, dispatches)))
    return EmergencyEventPageResponse(items=items, next_cursor=next_cursor)


@router.get("/events/{id}", response_model=EmergencyEventResponse)
async def get_event(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> EmergencyEventResponse:
    ev = await db.get(EmergencyEvent, id)
    if ev is None or ev.elder_user_id != access.elder_id:
        raise AppError(
            status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Emergency event not found."
        )
    dispatches = list(
        (
            await db.execute(
                select(EmergencyDispatch).where(EmergencyDispatch.emergency_event_id == ev.id)
            )
        )
        .scalars()
        .all()
    )
    return EmergencyEventResponse(**service.serialize_emergency(ev, dispatches))


@router.post("/events/{id}/acknowledge", response_model=EmergencyEventResponse)
async def acknowledge_event(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> EmergencyEventResponse:
    return EmergencyEventResponse(**(await service.acknowledge_emergency(db, access, id)))


@router.post("/events/{id}/resolve", response_model=EmergencyEventResponse)
async def resolve_event(
    id: uuid.UUID,
    payload: EmergencyResolveRequest | None = None,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> EmergencyEventResponse:
    req = payload or EmergencyResolveRequest()
    return EmergencyEventResponse(
        **(
            await service.resolve_emergency(
                db,
                access,
                id,
                false_alarm=req.false_alarm,
                resolution_note=req.resolution_note,
            )
        )
    )
