import hashlib
import json
import uuid
from datetime import UTC, datetime, timedelta
from typing import Any

from fastapi import status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.infrastructure.database.models import IdempotencyRecord


def hash_request_payload(payload: dict[str, Any]) -> str:
    canonical = json.dumps(payload, sort_keys=True, separators=(",", ":"), default=str)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


async def check_idempotency(
    db: AsyncSession,
    *,
    scope: str,
    user_id: uuid.UUID,
    idempotency_key: str | None,
    payload: dict[str, Any],
) -> tuple[int, dict[str, Any]] | None:
    """Return cached (status_code, body) if replayed, or raise 409 on hash mismatch."""
    if not idempotency_key:
        return None

    stmt = select(IdempotencyRecord).where(
        IdempotencyRecord.scope == scope,
        IdempotencyRecord.user_id == user_id,
        IdempotencyRecord.idempotency_key == idempotency_key,
    )
    existing = (await db.execute(stmt)).scalar_one_or_none()
    if existing is None:
        return None

    expires_at = (
        existing.expires_at.replace(tzinfo=UTC)
        if existing.expires_at.tzinfo is None
        else existing.expires_at
    )
    if expires_at <= datetime.now(UTC):
        await db.delete(existing)
        await db.flush()
        return None

    req_hash = hash_request_payload(payload)
    if existing.request_hash != req_hash:
        raise AppError(
            status.HTTP_409_CONFLICT,
            "IDEMPOTENCY_CONFLICT",
            "Idempotency-Key was already used with a different request payload.",
        )

    return existing.response_status, existing.response_body_json


def store_idempotency(
    db: AsyncSession,
    *,
    scope: str,
    user_id: uuid.UUID,
    idempotency_key: str | None,
    payload: dict[str, Any],
    response_status: int,
    response_body: dict[str, Any],
    ttl_hours: int = 24,
) -> None:
    if not idempotency_key:
        return
    db.add(
        IdempotencyRecord(
            idempotency_key=idempotency_key,
            scope=scope,
            user_id=user_id,
            request_hash=hash_request_payload(payload),
            response_status=response_status,
            response_body_json=response_body,
            expires_at=datetime.now(UTC) + timedelta(hours=ttl_hours),
        )
    )
