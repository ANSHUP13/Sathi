import logging
from collections.abc import Awaitable, Callable

from fastapi import Request, status
from redis.asyncio import Redis

from app.core.config import get_settings
from app.core.exceptions import AppError

logger = logging.getLogger(__name__)

_redis_client: Redis | None = None


def _get_redis() -> Redis:
    global _redis_client
    if _redis_client is None:
        settings = get_settings()
        _redis_client = Redis.from_url(
            settings.redis_url,
            decode_responses=True,
            socket_connect_timeout=0.5,
            socket_timeout=0.5,
        )
    return _redis_client


def rate_limit(
    *,
    scope: str,
    max_requests: int,
    window_seconds: int = 60,
) -> Callable[[Request], Awaitable[None]]:
    """Fixed-window Redis rate limiter dependency keyed by client IP."""

    async def _dependency(request: Request) -> None:
        settings = get_settings()
        if settings.app_env == "test":
            return

        forwarded_for = request.headers.get("X-Forwarded-For", "")
        client_ip = (
            forwarded_for.split(",", 1)[0].strip()
            if forwarded_for
            else (request.client.host if request.client else "unknown")
        )
        key = f"rl:{scope}:{client_ip}"
        try:
            client = _get_redis()
            count = await client.incr(key)
            if count == 1:
                await client.expire(key, window_seconds)
            if count > max_requests:
                raise AppError(
                    status.HTTP_429_TOO_MANY_REQUESTS,
                    "RATE_LIMITED",
                    "Too many requests. Please wait a moment and try again.",
                )
        except AppError:
            raise
        except Exception as exc:  # noqa: BLE001
            # Fail open when Redis is unreachable (e.g., local unit tests)
            logger.debug("Rate limiter bypassed for %s: %s", scope, exc)

    return _dependency
