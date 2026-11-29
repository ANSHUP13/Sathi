import uuid
from dataclasses import dataclass

import jwt
from fastapi import Depends, Path, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.security import decode_access_token
from app.infrastructure.database.models import (
    CareRelationship,
    CareRelationshipStatus,
    ConsentType,
    User,
    UserConsent,
    UserStatus,
)
from app.infrastructure.database.session import get_db

_bearer_scheme = HTTPBearer(auto_error=False)


@dataclass(frozen=True)
class ActorContext:
    user_id: uuid.UUID
    account_type: str
    session_id: uuid.UUID


@dataclass(frozen=True)
class ElderAccessContext:
    actor: ActorContext
    elder_id: uuid.UUID
    is_elder_self: bool
    relationship: CareRelationship | None

    def has_permission(self, permission_key: str) -> bool:
        if self.is_elder_self:
            return True
        if self.relationship is None:
            return False
        return bool(self.relationship.permissions_json.get(permission_key, False))


async def get_current_actor(
    credentials: HTTPAuthorizationCredentials | None = Depends(_bearer_scheme),
    db: AsyncSession = Depends(get_db),
) -> ActorContext:
    if credentials is None or not credentials.credentials:
        raise AppError(status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Authentication required.")

    try:
        payload = decode_access_token(credentials.credentials)
        user_id = uuid.UUID(payload["sub"])
        session_id = uuid.UUID(payload["session_id"])
        account_type = str(payload["account_type"])
    except jwt.ExpiredSignatureError as exc:
        raise AppError(
            status.HTTP_401_UNAUTHORIZED, "TOKEN_EXPIRED", "Access token has expired."
        ) from exc
    except (jwt.InvalidTokenError, KeyError, ValueError) as exc:
        raise AppError(status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Invalid access token.") from exc

    user = await db.get(User, user_id)
    if user is None or user.status != UserStatus.ACTIVE:
        raise AppError(
            status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "User account is inactive or missing."
        )

    return ActorContext(user_id=user_id, account_type=account_type, session_id=session_id)


async def resolve_elder_access(
    elder_id: uuid.UUID = Path(...),
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> ElderAccessContext:
    if actor.user_id == elder_id:
        return ElderAccessContext(
            actor=actor, elder_id=elder_id, is_elder_self=True, relationship=None
        )

    stmt = select(CareRelationship).where(
        CareRelationship.elder_user_id == elder_id,
        CareRelationship.caretaker_user_id == actor.user_id,
        CareRelationship.status == CareRelationshipStatus.ACTIVE,
    )
    rel = (await db.execute(stmt)).scalar_one_or_none()
    if rel is None:
        raise AppError(
            status.HTTP_403_FORBIDDEN,
            "FORBIDDEN",
            "You do not have an active care relationship for this elder.",
        )

    return ElderAccessContext(
        actor=actor, elder_id=elder_id, is_elder_self=False, relationship=rel
    )


def require_elder_self(access: ElderAccessContext) -> None:
    if not access.is_elder_self:
        raise AppError(
            status.HTTP_403_FORBIDDEN,
            "FORBIDDEN",
            "Only the elderly user can perform this action.",
        )


def require_permission(access: ElderAccessContext, permission_key: str) -> None:
    if not access.has_permission(permission_key):
        raise AppError(
            status.HTTP_403_FORBIDDEN,
            "FORBIDDEN",
            f"Missing required permission: {permission_key}.",
        )


async def is_consent_granted(
    db: AsyncSession, elder_id: uuid.UUID, consent_type: ConsentType
) -> bool:
    stmt = select(UserConsent).where(
        UserConsent.user_id == elder_id,
        UserConsent.consent_type == consent_type,
    )
    consent = (await db.execute(stmt)).scalar_one_or_none()
    return bool(consent and consent.granted)


async def require_consent(
    db: AsyncSession, elder_id: uuid.UUID, consent_type: ConsentType
) -> None:
    if not await is_consent_granted(db, elder_id, consent_type):
        raise AppError(
            status.HTTP_403_FORBIDDEN,
            "CONSENT_REQUIRED",
            f"Elder has not granted consent for {consent_type.value}.",
            details={"consent_type": consent_type.value},
        )
