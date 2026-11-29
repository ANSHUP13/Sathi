import logging
import uuid
from datetime import UTC, datetime
from typing import Any, ClassVar

from arq.connections import RedisSettings
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import get_settings
from app.core.permissions import is_consent_granted
from app.infrastructure.database.models import (
    CallSchedule,
    CallStatus,
    ConsentType,
    User,
    VoiceCall,
)
from app.infrastructure.database.session import AsyncSessionLocal
from app.infrastructure.telephony.base import (
    OutboundCallRequest,
    StubTelephonyProvider,
    TelephonyProvider,
)
from app.modules.emergency.service import escalate_unacknowledged_emergency
from app.modules.voice_companion.state_machine import VoiceCallStateMachine

logger = logging.getLogger(__name__)


async def execute_call_initiation(
    db: AsyncSession,
    voice_call_id: uuid.UUID,
    telephony: TelephonyProvider | None = None,
) -> CallStatus | None:
    """Validate consent and initiate outbound telephony call for a queued VoiceCall."""
    call = await db.get(VoiceCall, voice_call_id)
    if call is None or call.status not in (CallStatus.QUEUED, CallStatus.SCHEDULED):
        return call.status if call else None

    if call.status == CallStatus.SCHEDULED:
        VoiceCallStateMachine.transition(
            db, call, CallStatus.QUEUED, event_source="worker_precheck"
        )

    if not await is_consent_granted(db, call.elder_user_id, ConsentType.AI_VOICE_CALLS):
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.CANCELLED,
            event_source="worker_consent_gate",
            payload={"reason": "ai_voice_calls_consent_missing"},
        )
        await db.commit()
        return call.status

    elder = await db.get(User, call.elder_user_id)
    if elder is None or not elder.phone_e164:
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.INITIATING,
            event_source="worker",
        )
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.FAILED,
            event_source="worker",
            payload={"reason": "missing_elder_phone"},
        )
        call.failure_reason = "Elder phone number is missing."
        await db.commit()
        return call.status

    schedule = await db.get(CallSchedule, call.schedule_id) if call.schedule_id else None
    max_dur = schedule.max_duration_seconds if schedule else 600
    record_audio = await is_consent_granted(
        db, call.elder_user_id, ConsentType.RAW_AUDIO_RECORDING
    )

    VoiceCallStateMachine.transition(db, call, CallStatus.INITIATING, event_source="worker")
    call.initiated_at = datetime.now(UTC)

    provider = telephony or StubTelephonyProvider()
    try:
        res = await provider.initiate_outbound_call(
            OutboundCallRequest(
                voice_call_id=call.id,
                to_phone_e164=elder.phone_e164,
                language=call.language,
                stream_url=f"/internal/voice/stream/{call.id}",
                max_duration_seconds=max_dur,
                record_audio=record_audio,
            )
        )
        call.provider = res.provider
        call.provider_call_id = res.provider_call_id
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.RINGING,
            event_source="worker",
            payload={"provider": res.provider, "provider_call_id": res.provider_call_id},
        )
    except (OSError, RuntimeError, TimeoutError, ValueError) as exc:  # pragma: no cover
        call.failure_reason = str(exc)
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.FAILED,
            event_source="worker",
            payload={"error": str(exc)},
        )

    await db.commit()
    return call.status


async def initiate_voice_call_job(_ctx: dict[str, Any], event: dict[str, Any]) -> None:
    payload = event.get("payload", {})
    call_id = uuid.UUID(payload["voice_call_id"])
    async with AsyncSessionLocal() as db:
        await execute_call_initiation(db, call_id)


async def emergency_escalation_job(_ctx: dict[str, Any], event: dict[str, Any]) -> None:
    payload = event.get("payload", {})
    event_id = uuid.UUID(payload["emergency_event_id"])
    async with AsyncSessionLocal() as db:
        await escalate_unacknowledged_emergency(db, event_id)


async def handle_domain_event(_ctx: dict[str, Any], event: dict[str, Any]) -> None:
    """Process domain events dispatched from the transactional outbox."""
    logger.info("Processed domain event type=%s", event.get("event_type"))


class WorkerSettings:
    functions: ClassVar[list[Any]] = [
        handle_domain_event,
        initiate_voice_call_job,
        emergency_escalation_job,
    ]
    redis_settings = RedisSettings.from_dsn(get_settings().redis_url)
    max_jobs = 20
