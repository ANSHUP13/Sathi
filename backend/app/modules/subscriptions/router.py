import uuid
from datetime import UTC, datetime, timedelta
from typing import Literal

from fastapi import APIRouter, Depends, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.permissions import ActorContext, get_current_actor
from app.infrastructure.database.models import (
    DEFAULT_ENTITLEMENTS,
    Subscription,
    SubscriptionPlan,
    SubscriptionStatus,
)
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/subscriptions", tags=["Subscriptions"])


class SubscriptionResponse(BaseModel):
    id: uuid.UUID
    plan: str
    status: str
    provider: str
    expires_at: datetime | None


class SubscriptionVerifyRequest(BaseModel):
    provider: Literal["google_play", "internal_pilot"]
    receipt_token: str = Field(min_length=4, max_length=512)


class EntitlementsResponse(BaseModel):
    max_daily_calls: int
    max_caretakers: int
    voice_minutes_monthly: int


@router.get("", response_model=SubscriptionResponse)
async def get_subscription(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> SubscriptionResponse:
    stmt = (
        select(Subscription)
        .where(Subscription.user_id == actor.user_id)
        .order_by(Subscription.created_at.desc())
        .limit(1)
    )
    sub = (await db.execute(stmt)).scalar_one_or_none()
    if sub is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "No subscription found.")
    return SubscriptionResponse(
        id=sub.id,
        plan=sub.plan.value,
        status=sub.status.value,
        provider=sub.provider,
        expires_at=sub.expires_at,
    )


@router.post("/verify", response_model=SubscriptionResponse)
async def verify_subscription(
    payload: SubscriptionVerifyRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> SubscriptionResponse:
    stmt = (
        select(Subscription)
        .where(Subscription.user_id == actor.user_id)
        .order_by(Subscription.created_at.desc())
        .limit(1)
    )
    sub = (await db.execute(stmt)).scalar_one_or_none()
    if sub is None:
        sub = Subscription(user_id=actor.user_id)
        db.add(sub)

    if payload.provider == "internal_pilot" and payload.receipt_token.startswith("PLUS"):
        sub.plan = SubscriptionPlan.FAMILY_PLUS
        sub.entitlements_json = {
            "max_daily_calls": 4,
            "max_caretakers": 10,
            "voice_minutes_monthly": 1000,
        }
    else:
        sub.plan = SubscriptionPlan.FAMILY_BASIC
        sub.entitlements_json = dict(DEFAULT_ENTITLEMENTS)

    sub.provider = payload.provider
    sub.provider_subscription_id = payload.receipt_token[:64]
    sub.status = SubscriptionStatus.ACTIVE
    sub.expires_at = datetime.now(UTC) + timedelta(days=30)
    await db.commit()
    await db.refresh(sub)
    return SubscriptionResponse(
        id=sub.id,
        plan=sub.plan.value,
        status=sub.status.value,
        provider=sub.provider,
        expires_at=sub.expires_at,
    )


@router.get("/entitlements", response_model=EntitlementsResponse)
async def get_entitlements(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> EntitlementsResponse:
    stmt = (
        select(Subscription)
        .where(Subscription.user_id == actor.user_id)
        .order_by(Subscription.created_at.desc())
        .limit(1)
    )
    sub = (await db.execute(stmt)).scalar_one_or_none()
    entitlements = sub.entitlements_json if sub is not None else DEFAULT_ENTITLEMENTS
    return EntitlementsResponse(**entitlements)
