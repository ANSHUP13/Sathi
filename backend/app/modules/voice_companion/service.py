import uuid
from datetime import UTC, datetime
from zoneinfo import ZoneInfoNotFoundError

from fastapi import status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.idempotency import check_idempotency, store_idempotency
from app.core.pagination import parse_cursor_datetime
from app.core.permissions import ElderAccessContext, require_consent, require_permission
from app.infrastructure.database.models import (
    DEFAULT_RETRY_POLICY,
    CallFrequencyType,
    CallOutcome,
    CallSchedule,
    CallStatus,
    CallType,
    ConsentType,
    Notification,
    NotificationChannel,
    NotificationStatus,
    UserProfile,
    VoiceCall,
    VoiceCallEvent,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.modules.conversation.processor import process_completed_conversation
from app.modules.voice_companion.scheduling import compute_next_run_at, compute_retry_time
from app.modules.voice_companion.schemas import (
    CallScheduleInput,
    CallSchedulePatch,
    CallScheduleResponse,
    TelephonyWebhookPayload,
    VoiceCallPageResponse,
    VoiceCallResponse,
)
from app.modules.voice_companion.state_machine import VoiceCallStateMachine


def _serialize_schedule(row: CallSchedule) -> CallScheduleResponse:
    return CallScheduleResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        frequency_type=row.frequency_type.value,
        preferred_time_local=row.preferred_time_local,
        timezone=row.timezone,
        days_of_week=row.days_of_week,
        quiet_hours_start=row.quiet_hours_start,
        quiet_hours_end=row.quiet_hours_end,
        max_duration_seconds=row.max_duration_seconds,
        is_active=row.is_active,
        next_run_at=row.next_run_at,
    )


def _serialize_call(row: VoiceCall) -> VoiceCallResponse:
    return VoiceCallResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        schedule_id=row.schedule_id,
        scheduled_at=row.scheduled_at,
        initiated_at=row.initiated_at,
        completed_at=row.completed_at,
        call_type=row.call_type.value,
        language=row.language,
        status=row.status.value,
        duration_seconds=row.duration_seconds,
        outcome=row.outcome.value if row.outcome else None,
        retry_count=row.retry_count,
    )


async def list_schedules(
    db: AsyncSession, access: ElderAccessContext
) -> list[CallScheduleResponse]:
    stmt = (
        select(CallSchedule)
        .where(CallSchedule.elder_user_id == access.elder_id)
        .order_by(CallSchedule.created_at.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return [_serialize_schedule(r) for r in rows]


async def create_schedule(
    db: AsyncSession, access: ElderAccessContext, payload: CallScheduleInput
) -> CallScheduleResponse:
    require_permission(access, "can_manage_schedules")
    freq = CallFrequencyType(payload.frequency_type)
    try:
        next_run = compute_next_run_at(
            frequency_type=freq,
            preferred_time_local=payload.preferred_time_local,
            timezone_name=payload.timezone,
            days_of_week=payload.days_of_week,
        )
    except ZoneInfoNotFoundError as exc:
        raise AppError(
            status.HTTP_422_UNPROCESSABLE_ENTITY,
            "VALIDATION_ERROR",
            f"Invalid timezone: {payload.timezone}",
        ) from exc

    schedule = CallSchedule(
        elder_user_id=access.elder_id,
        frequency_type=freq,
        preferred_time_local=payload.preferred_time_local,
        timezone=payload.timezone,
        days_of_week=payload.days_of_week,
        quiet_hours_start=payload.quiet_hours_start,
        quiet_hours_end=payload.quiet_hours_end,
        max_duration_seconds=payload.max_duration_seconds,
        next_run_at=next_run,
    )
    db.add(schedule)
    await db.commit()
    await db.refresh(schedule)
    return _serialize_schedule(schedule)


async def update_schedule(
    db: AsyncSession,
    access: ElderAccessContext,
    schedule_id: uuid.UUID,
    payload: CallSchedulePatch,
) -> CallScheduleResponse:
    require_permission(access, "can_manage_schedules")
    schedule = await db.get(CallSchedule, schedule_id)
    if schedule is None or schedule.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Call schedule not found.")

    for key, value in payload.model_dump(exclude_unset=True).items():
        setattr(schedule, key, value)

    if schedule.is_active:
        schedule.next_run_at = compute_next_run_at(
            frequency_type=schedule.frequency_type,
            preferred_time_local=schedule.preferred_time_local,
            timezone_name=schedule.timezone,
            days_of_week=schedule.days_of_week,
        )
    else:
        schedule.next_run_at = None

    await db.commit()
    await db.refresh(schedule)
    return _serialize_schedule(schedule)


async def delete_schedule(
    db: AsyncSession, access: ElderAccessContext, schedule_id: uuid.UUID
) -> None:
    require_permission(access, "can_manage_schedules")
    schedule = await db.get(CallSchedule, schedule_id)
    if schedule is None or schedule.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Call schedule not found.")
    await db.delete(schedule)
    await db.commit()


async def list_calls(
    db: AsyncSession, access: ElderAccessContext, cursor: str | None, limit: int
) -> VoiceCallPageResponse:
    stmt = (
        select(VoiceCall)
        .where(VoiceCall.elder_user_id == access.elder_id)
        .order_by(VoiceCall.scheduled_at.desc(), VoiceCall.id.desc())
        .limit(limit + 1)
    )
    cursor_dt = parse_cursor_datetime(cursor)
    if cursor_dt is not None:
        stmt = stmt.where(VoiceCall.scheduled_at < cursor_dt)

    rows = list((await db.execute(stmt)).scalars().all())
    next_cursor = None
    if len(rows) > limit:
        next_cursor = rows[limit - 1].scheduled_at.isoformat()
        rows = rows[:limit]
    return VoiceCallPageResponse(
        items=[_serialize_call(r) for r in rows],
        next_cursor=next_cursor,
    )


async def get_call(
    db: AsyncSession, access: ElderAccessContext, call_id: uuid.UUID
) -> VoiceCallResponse:
    call = await db.get(VoiceCall, call_id)
    if call is None or call.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Voice call not found.")
    return _serialize_call(call)


async def trigger_immediate_call(
    db: AsyncSession, access: ElderAccessContext, idempotency_key: str | None
) -> VoiceCallResponse:
    await require_consent(db, access.elder_id, ConsentType.AI_VOICE_CALLS)
    req_payload = {"elder_id": str(access.elder_id), "action": "trigger_call"}
    cached = await check_idempotency(
        db,
        scope="voice_call_trigger",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_payload,
    )
    if cached is not None:
        return VoiceCallResponse(**cached[1])

    profile = await db.get(UserProfile, access.elder_id)
    language = profile.preferred_language if profile else "hi-IN"
    now = datetime.now(UTC)

    call = VoiceCall(
        elder_user_id=access.elder_id,
        scheduled_at=now,
        call_type=CallType.USER_REQUESTED,
        language=language,
        idempotency_key=f"manual:{access.elder_id}:{idempotency_key or uuid.uuid4()}",
        status=CallStatus.QUEUED,
    )
    db.add(call)
    await db.flush()

    db.add(
        VoiceCallEvent(
            voice_call_id=call.id,
            from_status=None,
            to_status=CallStatus.QUEUED,
            event_source="api",
            payload_json={"triggered_by": str(access.actor.user_id)},
        )
    )
    OutboxRepository(db).add_event(
        aggregate_type="voice_call",
        aggregate_id=call.id,
        event_type="ScheduledCallDue",
        payload={"voice_call_id": str(call.id), "elder_user_id": str(access.elder_id)},
    )
    if not access.is_elder_self:
        db.add(
            Notification(
                user_id=access.elder_id,
                elder_user_id=access.elder_id,
                notification_type="ai_checkin_call",
                channel=NotificationChannel.PUSH,
                title="📞 Saathi Check-In Call",
                body="Your family requested a Saathi check-in call with you.",
                delivery_status=NotificationStatus.SENT,
                sent_at=datetime.now(UTC),
                payload_json={
                    "voice_call_id": str(call.id),
                    "elder_user_id": str(access.elder_id),
                    "triggered_by_user_id": str(access.actor.user_id),
                },
            )
        )

    response_model = _serialize_call(call)
    store_idempotency(
        db,
        scope="voice_call_trigger",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_payload,
        response_status=status.HTTP_202_ACCEPTED,
        response_body=response_model.model_dump(mode="json"),
    )
    await db.commit()
    return response_model


async def retry_call(
    db: AsyncSession, access: ElderAccessContext, call_id: uuid.UUID
) -> VoiceCallResponse:
    require_permission(access, "can_manage_schedules")
    await require_consent(db, access.elder_id, ConsentType.AI_VOICE_CALLS)

    call = await db.get(VoiceCall, call_id)
    if call is None or call.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Voice call not found.")

    VoiceCallStateMachine.transition(
        db,
        call,
        CallStatus.QUEUED,
        event_source="api_manual_retry",
        payload={"actor": str(access.actor.user_id)},
    )
    call.retry_count += 1
    OutboxRepository(db).add_event(
        aggregate_type="voice_call",
        aggregate_id=call.id,
        event_type="ScheduledCallDue",
        payload={"voice_call_id": str(call.id), "elder_user_id": str(access.elder_id)},
    )
    if not access.is_elder_self:
        db.add(
            Notification(
                user_id=access.elder_id,
                elder_user_id=access.elder_id,
                notification_type="ai_checkin_call",
                channel=NotificationChannel.PUSH,
                title="📞 Saathi Check-In Call",
                body="Your family requested a Saathi check-in call with you.",
                delivery_status=NotificationStatus.SENT,
                sent_at=datetime.now(UTC),
                payload_json={
                    "voice_call_id": str(call.id),
                    "elder_user_id": str(access.elder_id),
                    "triggered_by_user_id": str(access.actor.user_id),
                },
            )
        )
    await db.commit()
    await db.refresh(call)
    return _serialize_call(call)


async def cancel_call(
    db: AsyncSession, access: ElderAccessContext, call_id: uuid.UUID
) -> VoiceCallResponse:
    require_permission(access, "can_manage_schedules")
    call = await db.get(VoiceCall, call_id)
    if call is None or call.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Voice call not found.")

    VoiceCallStateMachine.transition(
        db,
        call,
        CallStatus.CANCELLED,
        event_source="api",
        payload={"actor": str(access.actor.user_id)},
    )
    await db.commit()
    await db.refresh(call)
    return _serialize_call(call)


async def handle_telephony_webhook(
    db: AsyncSession, provider: str, payload: TelephonyWebhookPayload
) -> VoiceCallResponse:
    stmt = select(VoiceCall).where(
        VoiceCall.provider == provider,
        VoiceCall.provider_call_id == payload.provider_call_id,
    )
    call = (await db.execute(stmt)).scalar_one_or_none()
    if call is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Provider call not found.")

    target = CallStatus(payload.event_type)
    if call.status == target:
        return _serialize_call(call)

    now = datetime.now(UTC)
    VoiceCallStateMachine.transition(
        db,
        call,
        target,
        event_source=f"webhook:{provider}",
        payload=payload.metadata,
    )

    if target == CallStatus.ANSWERED:
        call.answered_at = now
    elif target in (CallStatus.COMPLETED, CallStatus.ESCALATION_REQUIRED):
        call.completed_at = now
        call.duration_seconds = payload.duration_seconds
        call.outcome = (
            CallOutcome(payload.outcome)
            if payload.outcome
            else (
                CallOutcome.ESCALATION_TRIGGERED
                if target == CallStatus.ESCALATION_REQUIRED
                else CallOutcome.COMPLETED_NORMAL
            )
        )
        await process_completed_conversation(
            db,
            call=call,
            transcript_text=payload.transcript_text or "",
        )
    elif target in (CallStatus.NO_ANSWER, CallStatus.FAILED):
        call.failure_reason = payload.failure_reason
        call.outcome = (
            CallOutcome.NO_ANSWER if target == CallStatus.NO_ANSWER else CallOutcome.PROVIDER_ERROR
        )
        await _schedule_retry_or_fail(db, call, now)

    await db.commit()
    await db.refresh(call)
    return _serialize_call(call)


async def _schedule_retry_or_fail(
    db: AsyncSession, call: VoiceCall, now_utc: datetime
) -> None:
    schedule = await db.get(CallSchedule, call.schedule_id) if call.schedule_id else None
    profile = await db.get(UserProfile, call.elder_user_id)
    tz_name = schedule.timezone if schedule else (profile.timezone if profile else "Asia/Kolkata")
    retry_policy = schedule.retry_policy_json if schedule else DEFAULT_RETRY_POLICY
    quiet_start = schedule.quiet_hours_start if schedule else datetime.strptime("21:00", "%H:%M").time()
    quiet_end = schedule.quiet_hours_end if schedule else datetime.strptime("08:00", "%H:%M").time()
    pref_time = (
        schedule.preferred_time_local if schedule else datetime.strptime("10:00", "%H:%M").time()
    )

    next_retry = compute_retry_time(
        retry_count=call.retry_count,
        retry_policy=retry_policy,
        timezone_name=tz_name,
        quiet_start=quiet_start,
        quiet_end=quiet_end,
        preferred_time_local=pref_time,
        now_utc=now_utc,
    )

    if next_retry is None:
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.TERMINAL_FAILURE,
            event_source="retry_policy",
            payload={"reason": "max_retries_exhausted"},
        )
        OutboxRepository(db).add_event(
            aggregate_type="voice_call",
            aggregate_id=call.id,
            event_type="CallFailed",
            payload={"voice_call_id": str(call.id), "elder_user_id": str(call.elder_user_id)},
        )
        return

    VoiceCallStateMachine.transition(
        db,
        call,
        CallStatus.RETRY_SCHEDULED,
        event_source="retry_policy",
        payload={"next_retry_at": next_retry.isoformat()},
    )
    call.retry_count += 1
    call.scheduled_at = next_retry
    OutboxRepository(db).add_event(
        aggregate_type="voice_call",
        aggregate_id=call.id,
        event_type="VoiceCallRetryScheduled",
        payload={
            "voice_call_id": str(call.id),
            "elder_user_id": str(call.elder_user_id),
            "scheduled_at": next_retry.isoformat(),
        },
    )
