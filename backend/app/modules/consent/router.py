from datetime import UTC, datetime

from fastapi import APIRouter, Depends, Path
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.permissions import ElderAccessContext, require_elder_self, resolve_elder_access
from app.infrastructure.database.models import AuditLog, ConsentType, UserConsent
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/elders/{elder_id}/consents", tags=["Users & Consent"])


class ConsentItem(BaseModel):
    consent_type: ConsentType
    granted: bool
    version: str
    granted_at: datetime | None
    revoked_at: datetime | None
    updated_at: datetime


class ConsentListResponse(BaseModel):
    items: list[ConsentItem]


class UpdateConsentRequest(BaseModel):
    granted: bool
    version: str = Field(default="1.0", max_length=32)


def _to_item(row: UserConsent) -> ConsentItem:
    return ConsentItem(
        consent_type=row.consent_type,
        granted=row.granted,
        version=row.version,
        granted_at=row.granted_at,
        revoked_at=row.revoked_at,
        updated_at=row.updated_at,
    )


@router.get("", response_model=ConsentListResponse)
async def list_consents(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ConsentListResponse:
    stmt = select(UserConsent).where(UserConsent.user_id == access.elder_id)
    rows = list((await db.execute(stmt)).scalars().all())
    return ConsentListResponse(items=[_to_item(r) for r in rows])


@router.put("/{consent_type}", response_model=ConsentItem)
async def set_consent(
    payload: UpdateConsentRequest,
    consent_type: ConsentType = Path(...),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ConsentItem:
    require_elder_self(access)
    now = datetime.now(UTC)
    stmt = select(UserConsent).where(
        UserConsent.user_id == access.elder_id,
        UserConsent.consent_type == consent_type,
    )
    row = (await db.execute(stmt)).scalar_one_or_none()
    if row is None:
        row = UserConsent(user_id=access.elder_id, consent_type=consent_type)
        db.add(row)

    row.granted = payload.granted
    row.version = payload.version
    if payload.granted:
        row.granted_at = now
        row.revoked_at = None
    else:
        row.revoked_at = now

    db.add(
        AuditLog(
            actor_user_id=access.actor.user_id,
            elder_user_id=access.elder_id,
            action="consent_updated",
            resource_type="user_consent",
            details_json={"consent_type": consent_type.value, "granted": payload.granted},
        )
    )
    OutboxRepository(db).add_event(
        aggregate_type="user_consent",
        aggregate_id=access.elder_id,
        event_type="ConsentUpdated",
        payload={
            "elder_user_id": str(access.elder_id),
            "consent_type": consent_type.value,
            "granted": payload.granted,
        },
    )
    await db.commit()
    await db.refresh(row)
    return _to_item(row)
