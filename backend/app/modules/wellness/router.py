import uuid
from datetime import UTC, date, datetime, timedelta
from statistics import mean
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, Header, Query, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.idempotency import check_idempotency, store_idempotency
from app.core.permissions import (
    ElderAccessContext,
    require_consent,
    require_permission,
    resolve_elder_access,
)
from app.infrastructure.database.models import (
    CheckinSource,
    ConsentType,
    Conversation,
    UserProfile,
    WellnessCheckin,
)
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/elders/{elder_id}/wellness", tags=["Wellness & Routines"])


class WellnessCheckinInput(BaseModel):
    checkin_date: date
    mood: int | None = Field(default=None, ge=1, le=5)
    energy: int | None = Field(default=None, ge=1, le=5)
    stress: int | None = Field(default=None, ge=1, le=5)
    sleep_quality: int | None = Field(default=None, ge=1, le=5)
    social_connection: int | None = Field(default=None, ge=1, le=5)
    note: str | None = None
    client_mutation_id: uuid.UUID | None = None


class WellnessCheckinResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    checkin_date: date
    mood: int | None
    energy: int | None
    stress: int | None
    sleep_quality: int | None
    social_connection: int | None
    note: str | None
    source: str


class WellnessCheckinListResponse(BaseModel):
    items: list[WellnessCheckinResponse]


class WellnessSummaryResponse(BaseModel):
    window_days: int
    checkin_count: int
    avg_mood: float | None
    avg_energy: float | None
    avg_sleep_quality: float | None
    trend_direction: str


class WellnessInsightItem(BaseModel):
    code: str
    message: str
    severity: str
    created_at: datetime


class WellnessInsightListResponse(BaseModel):
    items: list[WellnessInsightItem]


def _serialize_checkin(row: WellnessCheckin) -> WellnessCheckinResponse:
    return WellnessCheckinResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        checkin_date=row.checkin_date,
        mood=row.mood,
        energy=row.energy,
        stress=row.stress,
        sleep_quality=row.sleep_quality,
        social_connection=row.social_connection,
        note=row.note,
        source=row.source.value,
    )


async def _enforce_wellness_read(db: AsyncSession, access: ElderAccessContext) -> None:
    if access.is_elder_self:
        return
    require_permission(access, "can_view_wellness")
    await require_consent(db, access.elder_id, ConsentType.FAMILY_WELLNESS_SHARING)


@router.post(
    "/checkins",
    response_model=WellnessCheckinResponse,
    status_code=status.HTTP_201_CREATED,
)
async def upsert_checkin(
    payload: WellnessCheckinInput,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> WellnessCheckinResponse:
    effective_key = idempotency_key or (
        str(payload.client_mutation_id) if payload.client_mutation_id else None
    )
    req_dict = payload.model_dump(mode="json")
    cached = await check_idempotency(
        db,
        scope="wellness_checkin",
        user_id=access.actor.user_id,
        idempotency_key=effective_key,
        payload=req_dict,
    )
    if cached is not None:
        return WellnessCheckinResponse(**cached[1])

    stmt = select(WellnessCheckin).where(
        WellnessCheckin.elder_user_id == access.elder_id,
        WellnessCheckin.checkin_date == payload.checkin_date,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    source = (
        CheckinSource.MOBILE_APP if access.is_elder_self else CheckinSource.CARETAKER_ASSISTED
    )

    if row is None:
        row = WellnessCheckin(
            elder_user_id=access.elder_id,
            checkin_date=payload.checkin_date,
            source=source,
        )
        db.add(row)

    for field in ("mood", "energy", "stress", "sleep_quality", "social_connection", "note"):
        val = getattr(payload, field)
        if val is not None:
            setattr(row, field, val)
    row.client_mutation_id = payload.client_mutation_id
    await db.flush()

    res = _serialize_checkin(row)
    store_idempotency(
        db,
        scope="wellness_checkin",
        user_id=access.actor.user_id,
        idempotency_key=effective_key,
        payload=req_dict,
        response_status=status.HTTP_201_CREATED,
        response_body=res.model_dump(mode="json"),
    )
    await db.commit()
    return res


@router.get("/checkins", response_model=WellnessCheckinListResponse)
async def list_checkins(
    from_date: date | None = Query(default=None),
    to_date: date | None = Query(default=None),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> WellnessCheckinListResponse:
    await _enforce_wellness_read(db, access)
    stmt = select(WellnessCheckin).where(WellnessCheckin.elder_user_id == access.elder_id)
    if from_date:
        stmt = stmt.where(WellnessCheckin.checkin_date >= from_date)
    if to_date:
        stmt = stmt.where(WellnessCheckin.checkin_date <= to_date)
    stmt = stmt.order_by(WellnessCheckin.checkin_date.desc())
    rows = list((await db.execute(stmt)).scalars().all())
    return WellnessCheckinListResponse(items=[_serialize_checkin(r) for r in rows])


@router.get("/checkins/today", response_model=WellnessCheckinResponse | None)
async def get_today_checkin(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> WellnessCheckinResponse | None:
    await _enforce_wellness_read(db, access)
    profile = await db.get(UserProfile, access.elder_id)
    tz = ZoneInfo(profile.timezone if profile else "Asia/Kolkata")
    today_local = datetime.now(UTC).astimezone(tz).date()
    stmt = select(WellnessCheckin).where(
        WellnessCheckin.elder_user_id == access.elder_id,
        WellnessCheckin.checkin_date == today_local,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    return _serialize_checkin(row) if row else None


@router.get("/summary", response_model=WellnessSummaryResponse)
async def get_summary(
    window_days: int = Query(default=7, ge=1, le=90),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> WellnessSummaryResponse:
    await _enforce_wellness_read(db, access)
    since = datetime.now(UTC).date() - timedelta(days=window_days - 1)
    stmt = (
        select(WellnessCheckin)
        .where(
            WellnessCheckin.elder_user_id == access.elder_id,
            WellnessCheckin.checkin_date >= since,
        )
        .order_by(WellnessCheckin.checkin_date.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    moods = [r.mood for r in rows if r.mood is not None]
    energies = [r.energy for r in rows if r.energy is not None]
    sleeps = [r.sleep_quality for r in rows if r.sleep_quality is not None]

    avg_mood = round(mean(moods), 2) if moods else None
    if len(moods) < 3:
        direction = "insufficient_data"
    elif avg_mood is not None and avg_mood < 2.5:
        direction = "needs_attention"
    elif moods[-1] > moods[0]:
        direction = "improving"
    else:
        direction = "stable"

    return WellnessSummaryResponse(
        window_days=window_days,
        checkin_count=len(rows),
        avg_mood=avg_mood,
        avg_energy=round(mean(energies), 2) if energies else None,
        avg_sleep_quality=round(mean(sleeps), 2) if sleeps else None,
        trend_direction=direction,
    )


@router.get("/insights", response_model=WellnessInsightListResponse)
async def get_insights(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> WellnessInsightListResponse:
    await _enforce_wellness_read(db, access)
    now = datetime.now(UTC)
    since_dt = now - timedelta(days=7)
    since_date = since_dt.date()

    checkins = list(
        (
            await db.execute(
                select(WellnessCheckin)
                .where(
                    WellnessCheckin.elder_user_id == access.elder_id,
                    WellnessCheckin.checkin_date >= since_date,
                )
                .order_by(WellnessCheckin.checkin_date.desc())
            )
        )
        .scalars()
        .all()
    )
    convs = list(
        (
            await db.execute(
                select(Conversation).where(
                    Conversation.elder_user_id == access.elder_id,
                    Conversation.started_at >= since_dt,
                    Conversation.deleted_at.is_(None),
                )
            )
        )
        .scalars()
        .all()
    )

    items: list[WellnessInsightItem] = []
    lonely_count = sum(1 for c in convs if c.structured_outcome_json.get("loneliness_signal"))
    if lonely_count >= 2:
        items.append(
            WellnessInsightItem(
                code="RECURRING_LONELINESS_SIGNAL",
                message="Repeated signs of loneliness were noted this week. A family call or favorite activity may help.",
                severity="gentle_attention",
                created_at=now,
            )
        )

    low_mood_days = sum(1 for r in checkins if r.mood is not None and r.mood <= 2)
    if low_mood_days >= 3:
        items.append(
            WellnessInsightItem(
                code="LOW_MOOD_STREAK",
                message="Mood check-ins have been low for several days recently.",
                severity="gentle_attention",
                created_at=now,
            )
        )

    if not items and checkins:
        items.append(
            WellnessInsightItem(
                code="STEADY_CHECKINS",
                message="Regular check-ins are being recorded cleanly.",
                severity="info",
                created_at=now,
            )
        )

    return WellnessInsightListResponse(items=items)
