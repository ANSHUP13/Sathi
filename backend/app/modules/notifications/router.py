import uuid
from datetime import UTC, datetime, time
from typing import Any

from fastapi import APIRouter, Depends, Query, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.pagination import parse_cursor_datetime
from app.core.permissions import ActorContext, get_current_actor
from app.infrastructure.database.models import Notification, NotificationStatus
from app.infrastructure.database.session import get_db
from app.modules.notifications.service import get_or_create_preferences

router = APIRouter(prefix="/notifications", tags=["Notifications"])


class NotificationResponse(BaseModel):
    id: uuid.UUID
    notification_type: str
    channel: str
    title: str
    body: str
    delivery_status: str
    acknowledged_at: datetime | None
    payload_json: dict[str, Any] = Field(default_factory=dict)
    created_at: datetime


class NotificationPageResponse(BaseModel):
    items: list[NotificationResponse]
    next_cursor: str | None = None


class NotificationPreferencesResponse(BaseModel):
    push_enabled: bool
    sms_enabled: bool
    quiet_hours_start: time
    quiet_hours_end: time
    max_daily_non_emergency: int


class NotificationPreferencesPatch(BaseModel):
    push_enabled: bool | None = None
    sms_enabled: bool | None = None
    quiet_hours_start: time | None = None
    quiet_hours_end: time | None = None
    max_daily_non_emergency: int | None = Field(default=None, ge=0, le=50)


def _serialize(row: Notification) -> NotificationResponse:
    return NotificationResponse(
        id=row.id,
        notification_type=row.notification_type,
        channel=row.channel.value,
        title=row.title,
        body=row.body,
        delivery_status=row.delivery_status.value,
        acknowledged_at=row.acknowledged_at,
        payload_json=dict(row.payload_json or {}),
        created_at=row.created_at,
    )


@router.get("", response_model=NotificationPageResponse)
async def list_notifications(
    cursor: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> NotificationPageResponse:
    stmt = (
        select(Notification)
        .where(Notification.user_id == actor.user_id)
        .order_by(Notification.created_at.desc(), Notification.id.desc())
        .limit(limit + 1)
    )
    cursor_dt = parse_cursor_datetime(cursor)
    if cursor_dt is not None:
        stmt = stmt.where(Notification.created_at < cursor_dt)

    rows = list((await db.execute(stmt)).scalars().all())
    next_cursor = None
    if len(rows) > limit:
        next_cursor = rows[limit - 1].created_at.isoformat()
        rows = rows[:limit]
    return NotificationPageResponse(items=[_serialize(r) for r in rows], next_cursor=next_cursor)


@router.patch("/preferences", response_model=NotificationPreferencesResponse)
async def update_preferences(
    payload: NotificationPreferencesPatch,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> NotificationPreferencesResponse:
    pref = await get_or_create_preferences(db, actor.user_id)
    for key, value in payload.model_dump(exclude_unset=True).items():
        setattr(pref, key, value)
    await db.commit()
    await db.refresh(pref)
    return NotificationPreferencesResponse(
        push_enabled=pref.push_enabled,
        sms_enabled=pref.sms_enabled,
        quiet_hours_start=pref.quiet_hours_start,
        quiet_hours_end=pref.quiet_hours_end,
        max_daily_non_emergency=pref.max_daily_non_emergency,
    )


@router.post("/{id}/acknowledge", response_model=NotificationResponse)
async def acknowledge_notification(
    id: uuid.UUID,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> NotificationResponse:
    row = await db.get(Notification, id)
    if row is None or row.user_id != actor.user_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Notification not found.")
    row.acknowledged_at = datetime.now(UTC)
    row.delivery_status = NotificationStatus.ACKNOWLEDGED
    await db.commit()
    await db.refresh(row)
    return _serialize(row)
