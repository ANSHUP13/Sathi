import uuid
from datetime import date, datetime, time
from typing import Literal
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Header, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.idempotency import check_idempotency, store_idempotency
from app.core.permissions import ElderAccessContext, require_permission, resolve_elder_access
from app.infrastructure.database.models import (
    Routine,
    RoutineCategory,
    RoutineCompletion,
    RoutineCompletionStatus,
    UserProfile,
)
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/elders/{elder_id}/routines", tags=["Wellness & Routines"])


class RoutineInput(BaseModel):
    title: str = Field(min_length=1, max_length=120)
    category: Literal[
        "walking", "hydration", "sleep", "medication_habit", "hobby", "social", "other"
    ] = "other"
    preferred_time_local: time | None = None
    frequency: str = Field(default="daily", max_length=32)


class RoutinePatch(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=120)
    preferred_time_local: time | None = None
    is_active: bool | None = None


class RoutineResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    title: str
    category: str
    preferred_time_local: time | None
    frequency: str
    is_active: bool
    completed_today: bool = False


class RoutineListResponse(BaseModel):
    items: list[RoutineResponse]


class RoutineCompleteInput(BaseModel):
    completion_date: date
    status: Literal["completed", "skipped"] = "completed"
    note: str | None = None
    client_mutation_id: uuid.UUID | None = None


class RoutineCompletionResponse(BaseModel):
    id: uuid.UUID
    routine_id: uuid.UUID
    completion_date: date
    status: str
    note: str | None
    recorded_at: datetime


def _serialize_routine(row: Routine, *, completed_today: bool = False) -> RoutineResponse:
    return RoutineResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        title=row.title,
        category=row.category.value,
        preferred_time_local=row.preferred_time_local,
        frequency=row.frequency,
        is_active=row.is_active,
        completed_today=completed_today,
    )


@router.get("", response_model=RoutineListResponse)
async def list_routines(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> RoutineListResponse:
    profile = await db.get(UserProfile, access.elder_id)
    try:
        tz = ZoneInfo((profile.timezone if profile else None) or "Asia/Kolkata")
    except Exception:  # noqa: BLE001
        tz = ZoneInfo("Asia/Kolkata")
    today_local = datetime.now(tz).date()

    stmt = (
        select(Routine)
        .where(Routine.elder_user_id == access.elder_id, Routine.is_active.is_(True))
        .order_by(Routine.created_at.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    completed_ids = set(
        (
            await db.execute(
                select(RoutineCompletion.routine_id).where(
                    RoutineCompletion.elder_user_id == access.elder_id,
                    RoutineCompletion.completion_date == today_local,
                    RoutineCompletion.status == RoutineCompletionStatus.COMPLETED,
                )
            )
        )
        .scalars()
        .all()
    )
    return RoutineListResponse(
        items=[_serialize_routine(r, completed_today=(r.id in completed_ids)) for r in rows]
    )


@router.post("", response_model=RoutineResponse, status_code=status.HTTP_201_CREATED)
async def create_routine(
    payload: RoutineInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> RoutineResponse:
    if not access.is_elder_self:
        require_permission(access, "can_manage_health")
    row = Routine(
        elder_user_id=access.elder_id,
        title=payload.title,
        category=RoutineCategory(payload.category),
        preferred_time_local=payload.preferred_time_local,
        frequency=payload.frequency,
    )
    db.add(row)
    await db.commit()
    await db.refresh(row)
    return _serialize_routine(row)


@router.patch("/{id}", response_model=RoutineResponse)
async def update_routine(
    id: uuid.UUID,
    payload: RoutinePatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> RoutineResponse:
    if not access.is_elder_self:
        require_permission(access, "can_manage_health")
    row = await db.get(Routine, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Routine not found.")
    for key, value in payload.model_dump(exclude_unset=True).items():
        setattr(row, key, value)
    await db.commit()
    await db.refresh(row)
    return _serialize_routine(row)


@router.delete("/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_routine(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    if not access.is_elder_self:
        require_permission(access, "can_manage_health")
    row = await db.get(Routine, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Routine not found.")
    await db.delete(row)
    await db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post(
    "/{id}/complete",
    response_model=RoutineCompletionResponse,
    status_code=status.HTTP_201_CREATED,
)
async def complete_routine(
    id: uuid.UUID,
    payload: RoutineCompleteInput,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> RoutineCompletionResponse:
    routine = await db.get(Routine, id)
    if routine is None or routine.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Routine not found.")

    effective_key = idempotency_key or (
        str(payload.client_mutation_id) if payload.client_mutation_id else None
    )
    req_dict = {"routine_id": str(id), **payload.model_dump(mode="json")}
    cached = await check_idempotency(
        db,
        scope="routine_complete",
        user_id=access.actor.user_id,
        idempotency_key=effective_key,
        payload=req_dict,
    )
    if cached is not None:
        return RoutineCompletionResponse(**cached[1])

    stmt = select(RoutineCompletion).where(
        RoutineCompletion.routine_id == id,
        RoutineCompletion.completion_date == payload.completion_date,
    )
    completion = (await db.execute(stmt)).scalar_one_or_none()
    if completion is None:
        completion = RoutineCompletion(
            routine_id=id,
            elder_user_id=access.elder_id,
            completion_date=payload.completion_date,
        )
        db.add(completion)

    completion.status = RoutineCompletionStatus(payload.status)
    completion.note = payload.note
    completion.client_mutation_id = payload.client_mutation_id
    await db.flush()

    res = RoutineCompletionResponse(
        id=completion.id,
        routine_id=completion.routine_id,
        completion_date=completion.completion_date,
        status=completion.status.value,
        note=completion.note,
        recorded_at=completion.recorded_at,
    )
    store_idempotency(
        db,
        scope="routine_complete",
        user_id=access.actor.user_id,
        idempotency_key=effective_key,
        payload=req_dict,
        response_status=status.HTTP_201_CREATED,
        response_body=res.model_dump(mode="json"),
    )
    await db.commit()
    return res
