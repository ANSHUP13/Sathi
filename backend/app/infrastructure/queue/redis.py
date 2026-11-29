from typing import Any

from arq import create_pool
from arq.connections import ArqRedis, RedisSettings

from app.core.config import get_settings


class JobQueueClient:
    """Thin ARQ/Redis job enqueue wrapper with deterministic job IDs."""

    def __init__(self, pool: ArqRedis | None = None) -> None:
        self._pool = pool

    async def connect(self) -> None:
        if self._pool is None:
            settings = get_settings()
            self._pool = await create_pool(RedisSettings.from_dsn(settings.redis_url))

    async def close(self) -> None:
        if self._pool is not None:
            await self._pool.close()
            self._pool = None

    async def enqueue(self, function_name: str, payload: dict[str, Any], job_id: str) -> None:
        if self._pool is None:
            await self.connect()
        assert self._pool is not None
        await self._pool.enqueue_job(function_name, payload, _job_id=job_id)
