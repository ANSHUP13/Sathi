import uuid
from datetime import UTC, datetime
from typing import Literal

from fastapi import APIRouter, Depends, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.permissions import ElderAccessContext, resolve_elder_access
from app.infrastructure.database.models import (
    EngagementSource,
    EngagementStatus,
    EngagementType,
    FamilyEngagement,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/elders/{elder_id}/family/engagement", tags=["Family Engagement"])


class FamilyEngagementInput(BaseModel):
    caretaker_user_id: uuid.UUID | None = None
    engagement_type: Literal["call", "visit", "occasion"] = "call"
    title: str = Field(min_length=1, max_length=160)
    scheduled_at: datetime


class RescheduleInput(BaseModel):
    scheduled_at: datetime


class FamilyEngagementResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    caretaker_user_id: uuid.UUID | None
    engagement_type: str
    title: str
    scheduled_at: datetime | None
    completed_at: datetime | None
    status: str
    source: str


class FamilyEngagementListResponse(BaseModel):
    items: list[FamilyEngagementResponse]


def _serialize(row: FamilyEngagement) -> FamilyEngagementResponse:
    return FamilyEngagementResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        caretaker_user_id=row.caretaker_user_id,
        engagement_type=row.engagement_type.value,
        title=row.title,
        scheduled_at=row.scheduled_at,
        completed_at=row.completed_at,
        status=row.status.value,
        source=row.source.value,
    )


@router.get("", response_model=FamilyEngagementListResponse)
async def list_engagements(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> FamilyEngagementListResponse:
    stmt = (
        select(FamilyEngagement)
        .where(FamilyEngagement.elder_user_id == access.elder_id)
        .order_by(FamilyEngagement.created_at.desc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return FamilyEngagementListResponse(items=[_serialize(r) for r in rows])


@router.post(
    "/schedule", response_model=FamilyEngagementResponse, status_code=status.HTTP_201_CREATED
)
async def schedule_engagement(
    payload: FamilyEngagementInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> FamilyEngagementResponse:
    row = FamilyEngagement(
        elder_user_id=access.elder_id,
        caretaker_user_id=payload.caretaker_user_id
        or (None if access.is_elder_self else access.actor.user_id),
        engagement_type=EngagementType(payload.engagement_type),
        title=payload.title,
        scheduled_at=payload.scheduled_at,
        status=EngagementStatus.SCHEDULED,
        source=(
            EngagementSource.ELDER_REQUEST
            if access.is_elder_self
            else EngagementSource.SCHEDULE
        ),
    )
    db.add(row)
    await db.flush()
    OutboxRepository(db).add_event(
        aggregate_type="family_engagement",
        aggregate_id=row.id,
        event_type="FamilyCallReminderDue",
        payload={"engagement_id": str(row.id), "elder_user_id": str(access.elder_id)},
    )
    await db.commit()
    await db.refresh(row)
    return _serialize(row)


@router.post("/{id}/complete", response_model=FamilyEngagementResponse)
async def complete_engagement(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> FamilyEngagementResponse:
    row = await db.get(FamilyEngagement, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Engagement not found.")
    row.status = EngagementStatus.COMPLETED
    row.completed_at = datetime.now(UTC)
    await db.commit()
    await db.refresh(row)
    return _serialize(row)


@router.post("/{id}/reschedule", response_model=FamilyEngagementResponse)
async def reschedule_engagement(
    id: uuid.UUID,
    payload: RescheduleInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> FamilyEngagementResponse:
    row = await db.get(FamilyEngagement, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Engagement not found.")
    row.scheduled_at = payload.scheduled_at
    row.status = EngagementStatus.RESCHEDULED
    await db.commit()
    await db.refresh(row)
    return _serialize(row)
