import asyncio
import logging
from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.core.config import get_settings
from app.core.logging import configure_logging
from app.infrastructure.database.models import (
    CallFrequencyType,
    CallSchedule,
    CallStatus,
    CallType,
    UserProfile,
    VoiceCall,
    VoiceCallEvent,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.database.session import AsyncSessionLocal
from app.infrastructure.queue.redis import JobQueueClient
from app.modules.voice_companion.scheduling import compute_next_run_at

logger = logging.getLogger(__name__)

EVENT_TO_JOB = {
    "ElderRegistered": "handle_domain_event",
    "UserRegistered": "handle_domain_event",
    "CaregiverInvited": "handle_domain_event",
    "CaregiverAcceptedInvitation": "handle_domain_event",
    "ConsentUpdated": "handle_domain_event",
    "UserDeletionRequested": "handle_domain_event",
    "ScheduledCallDue": "initiate_voice_call_job",
    "CallCompleted": "handle_domain_event",
    "CallFailed": "handle_domain_event",
    "VoiceCallRetryScheduled": "handle_domain_event",
    "UrgentHelpFlagged": "handle_domain_event",
    "FamilyCallReminderDue": "handle_domain_event",
    "EmergencyTriggered": "emergency_escalation_job",
}


async def poll_due_call_schedules(
    session_factory: async_sessionmaker[AsyncSession] = AsyncSessionLocal,
    batch_size: int = 100,
    now_utc: datetime | None = None,
) -> int:
    """Materialize due call schedules into idempotent VoiceCall + OutboxEvent rows."""
    now = now_utc or datetime.now(UTC)
    created_count = 0

    async with session_factory() as db:
        stmt = (
            select(CallSchedule)
            .where(
                CallSchedule.is_active.is_(True),
                CallSchedule.next_run_at.is_not(None),
                CallSchedule.next_run_at <= now,
            )
            .order_by(CallSchedule.next_run_at.asc())
            .limit(batch_size)
            .with_for_update(skip_locked=True)
        )
        schedules = list((await db.execute(stmt)).scalars().all())
        outbox = OutboxRepository(db)

        for schedule in schedules:
            due_at = schedule.next_run_at
            assert due_at is not None
            if due_at.tzinfo is None:
                due_at = due_at.replace(tzinfo=UTC)
            idem_key = f"sched:{schedule.id}:{due_at.isoformat()}"

            existing = (
                await db.execute(select(VoiceCall).where(VoiceCall.idempotency_key == idem_key))
            ).scalar_one_or_none()

            if existing is None:
                profile = await db.get(UserProfile, schedule.elder_user_id)
                language = profile.preferred_language if profile else "hi-IN"
                call = VoiceCall(
                    elder_user_id=schedule.elder_user_id,
                    schedule_id=schedule.id,
                    scheduled_at=due_at,
                    call_type=CallType.SCHEDULED_CHECKIN,
                    language=language,
                    idempotency_key=idem_key,
                    status=CallStatus.QUEUED,
                )
                db.add(call)
                await db.flush()
                db.add(
                    VoiceCallEvent(
                        voice_call_id=call.id,
                        from_status=None,
                        to_status=CallStatus.QUEUED,
                        event_source="scheduler",
                        payload_json={"schedule_id": str(schedule.id)},
                    )
                )
                outbox.add_event(
                    aggregate_type="voice_call",
                    aggregate_id=call.id,
                    event_type="ScheduledCallDue",
                    payload={
                        "voice_call_id": str(call.id),
                        "elder_user_id": str(schedule.elder_user_id),
                    },
                )
                created_count += 1

            if schedule.frequency_type == CallFrequencyType.ONE_TIME:
                schedule.is_active = False
                schedule.next_run_at = None
            else:
                schedule.next_run_at = compute_next_run_at(
                    frequency_type=schedule.frequency_type,
                    preferred_time_local=schedule.preferred_time_local,
                    timezone_name=schedule.timezone,
                    days_of_week=schedule.days_of_week,
                    after_utc=max(now, due_at),
                )

        await db.commit()
    return created_count


async def dispatch_outbox_batch(
    queue_client: JobQueueClient,
    batch_size: int = 100,
    session_factory: async_sessionmaker[AsyncSession] = AsyncSessionLocal,
) -> int:
    """Poll pending outbox events and enqueue idempotent ARQ jobs."""
    async with session_factory() as db:
        repo = OutboxRepository(db)
        events = await repo.fetch_pending_for_dispatch(limit=batch_size)
        dispatched = 0
        for event in events:
            job_fn = EVENT_TO_JOB.get(event.event_type, "handle_domain_event")
            try:
                await queue_client.enqueue(
                    job_fn,
                    {"event_type": event.event_type, "payload": event.payload_json},
                    job_id=f"outbox:{event.id}",
                )
                repo.mark_dispatched(event)
                dispatched += 1
            except (OSError, RuntimeError, TimeoutError, ValueError) as exc:  # pragma: no cover
                logger.warning("Failed to dispatch outbox event %s: %s", event.id, exc)
                repo.mark_retry_or_failed(event, str(exc))
        await db.commit()
        return dispatched


async def run_scheduler_loop() -> None:  # pragma: no cover
    configure_logging()
    settings = get_settings()
    queue_client = JobQueueClient()
    await queue_client.connect()
    logger.info("Outbox & call scheduler started")
    try:
        while True:
            await poll_due_call_schedules(
                AsyncSessionLocal, batch_size=settings.outbox_batch_size
            )
            await dispatch_outbox_batch(
                queue_client, batch_size=settings.outbox_batch_size
            )
            await asyncio.sleep(settings.outbox_poll_interval_seconds)
    finally:
        await queue_client.close()


if __name__ == "__main__":  # pragma: no cover
    asyncio.run(run_scheduler_loop())
