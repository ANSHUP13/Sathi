import uuid
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.infrastructure.database.models import OutboxEvent, OutboxStatus


class OutboxRepository:
    """Transactional outbox persistence and dispatch state management."""

    MAX_ATTEMPTS = 10

    def __init__(self, db: AsyncSession) -> None:
        self.db = db

    def add_event(
        self,
        aggregate_type: str,
        aggregate_id: uuid.UUID,
        event_type: str,
        payload: dict[str, Any],
    ) -> OutboxEvent:
        event = OutboxEvent(
            aggregate_type=aggregate_type,
            aggregate_id=aggregate_id,
            event_type=event_type,
            payload_json=payload,
            status=OutboxStatus.PENDING,
        )
        self.db.add(event)
        return event

    async def fetch_pending_for_dispatch(self, limit: int = 100) -> list[OutboxEvent]:
        now = datetime.now(UTC)
        stmt = (
            select(OutboxEvent)
            .where(OutboxEvent.status == OutboxStatus.PENDING, OutboxEvent.available_at <= now)
            .order_by(OutboxEvent.created_at.asc())
            .limit(limit)
            .with_for_update(skip_locked=True)
        )
        result = await self.db.execute(stmt)
        return list(result.scalars().all())

    def mark_dispatched(self, event: OutboxEvent) -> None:
        event.status = OutboxStatus.DISPATCHED
        event.dispatched_at = datetime.now(UTC)
        event.last_error = None

    def mark_retry_or_failed(self, event: OutboxEvent, error_message: str) -> None:
        event.attempts += 1
        event.last_error = error_message[:1000]
        if event.attempts >= self.MAX_ATTEMPTS:
            event.status = OutboxStatus.FAILED
        else:
            backoff_seconds = min(3600, (2**event.attempts) * 5)
            event.available_at = datetime.now(UTC) + timedelta(seconds=backoff_seconds)
