from httpx import AsyncClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.infrastructure.database.models import OutboxEvent, OutboxStatus
from app.infrastructure.database.outbox import OutboxRepository
from tests.test_identity_and_users import register_account


async def test_registration_emits_outbox_event_and_dispatches(
    client: AsyncClient,
    db_sessionmaker: async_sessionmaker[AsyncSession],
) -> None:
    auth = await register_account(client, phone_e164="+919833333333")
    user_id = auth["user"]["id"]

    async with db_sessionmaker() as db:
        repo = OutboxRepository(db)
        events = await repo.fetch_pending_for_dispatch(limit=10)
        assert any(
            str(e.aggregate_id) == user_id and e.event_type == "ElderRegistered"
            for e in events
        )
        for ev in events:
            repo.mark_dispatched(ev)
        await db.commit()

        remaining = (
            await db.execute(select(OutboxEvent).where(OutboxEvent.status == OutboxStatus.PENDING))
        ).scalars().all()
        assert len(remaining) == 0
