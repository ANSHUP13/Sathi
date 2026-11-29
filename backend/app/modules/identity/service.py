import uuid
from datetime import UTC, datetime, timedelta

from fastapi import status
from sqlalchemy import or_, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import get_settings
from app.core.exceptions import AppError
from app.core.security import (
    create_access_token,
    generate_refresh_token,
    hash_password,
    hash_refresh_token,
    verify_password,
)
from app.infrastructure.auth.google import GoogleTokenVerifier
from app.infrastructure.database.models import (
    AccountType,
    CareContact,
    ConsentType,
    HealthProfile,
    RefreshToken,
    Subscription,
    User,
    UserConsent,
    UserDevice,
    UserProfile,
    UserStatus,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.modules.identity.schemas import (
    AuthTokenResponse,
    EmergencyContactRegistrationInput,
    GoogleAuthRequest,
    HealthSummaryRegistrationInput,
    LoginRequest,
    RegisterRequest,
    UserProfileResponse,
)


def _to_user_profile_response(user: User, profile: UserProfile) -> UserProfileResponse:
    prefs = dict(profile.preferences_json or {})
    return UserProfileResponse(
        id=user.id,
        email=user.email,
        phone_e164=user.phone_e164,
        account_type=user.account_type.value,
        status=user.status.value,
        display_name=profile.display_name,
        preferred_name=profile.preferred_name,
        date_of_birth=profile.date_of_birth,
        timezone=profile.timezone,
        preferred_language=profile.preferred_language,
        address=profile.address_json,
        setup_completed=bool(prefs.get("setup_completed", False)),
        preferences=prefs,
    )


async def _issue_session_tokens(
    db: AsyncSession,
    user: User,
    profile: UserProfile,
    device_id: str,
    session_id: uuid.UUID | None = None,
    is_new_user: bool = False,
) -> AuthTokenResponse:
    settings = get_settings()
    sid = session_id or uuid.uuid4()
    raw_refresh = generate_refresh_token()

    db.add(
        RefreshToken(
            user_id=user.id,
            session_id=sid,
            token_hash=hash_refresh_token(raw_refresh),
            device_id=device_id,
            expires_at=datetime.now(UTC)
            + timedelta(days=settings.refresh_token_expire_days),
        )
    )

    device_stmt = select(UserDevice).where(
        UserDevice.user_id == user.id, UserDevice.device_id == device_id
    )
    device = (await db.execute(device_stmt)).scalar_one_or_none()
    if device is None:
        db.add(UserDevice(user_id=user.id, device_id=device_id))
    else:
        device.last_seen_at = datetime.now(UTC)

    access_token, expires_in = create_access_token(user.id, user.account_type.value, sid)
    return AuthTokenResponse(
        access_token=access_token,
        refresh_token=raw_refresh,
        expires_in=expires_in,
        is_new_user=is_new_user,
        user=_to_user_profile_response(user, profile),
    )


async def _initialize_new_user_records(
    db: AsyncSession,
    *,
    user: User,
    display_name: str,
    preferred_name: str | None,
    date_of_birth: object | None,
    timezone_name: str,
    preferred_language: str,
    address: dict | None,
    emergency_contact: EmergencyContactRegistrationInput | None,
    health_info: HealthSummaryRegistrationInput | None,
) -> UserProfile:
    setup_done = (user.account_type != AccountType.ELDER) or (emergency_contact is not None)
    profile = UserProfile(
        user_id=user.id,
        display_name=display_name,
        preferred_name=preferred_name,
        date_of_birth=date_of_birth,  # type: ignore[arg-type]
        timezone=timezone_name,
        preferred_language=preferred_language,
        address_json=address or {},
        preferences_json={"setup_completed": setup_done},
    )
    db.add(profile)

    if user.account_type == AccountType.ELDER:
        for consent_type in ConsentType:
            db.add(UserConsent(user_id=user.id, consent_type=consent_type, granted=False))

        if emergency_contact is not None:
            db.add(
                CareContact(
                    elder_user_id=user.id,
                    name=emergency_contact.name,
                    relationship=emergency_contact.relationship,
                    phone_e164=emergency_contact.phone_e164,
                    priority=1,
                    is_primary=True,
                    is_emergency_contact=True,
                )
            )

        if health_info is not None:
            hospital = (
                {"name": health_info.preferred_hospital_name}
                if health_info.preferred_hospital_name
                else {}
            )
            db.add(
                HealthProfile(
                    elder_user_id=user.id,
                    medical_conditions_json=health_info.medical_conditions,
                    allergies_json=health_info.allergies,
                    preferred_hospital_json=hospital,
                    notes=health_info.notes,
                )
            )

    db.add(Subscription(user_id=user.id))
    OutboxRepository(db).add_event(
        aggregate_type="user",
        aggregate_id=user.id,
        event_type="ElderRegistered" if user.account_type == AccountType.ELDER else "UserRegistered",
        payload={"user_id": str(user.id), "account_type": user.account_type.value},
    )
    return profile


async def register_user(db: AsyncSession, payload: RegisterRequest) -> AuthTokenResponse:
    normalized_email = payload.email.lower() if payload.email else None
    conditions = []
    if normalized_email:
        conditions.append(User.email == normalized_email)
    if payload.phone_e164:
        conditions.append(User.phone_e164 == payload.phone_e164)

    existing = (await db.execute(select(User).where(or_(*conditions)))).scalar_one_or_none()
    if existing is not None:
        raise AppError(
            status.HTTP_409_CONFLICT,
            "CONFLICT",
            "An account with this email or phone already exists.",
        )

    user = User(
        email=normalized_email,
        phone_e164=payload.phone_e164,
        password_hash=hash_password(payload.password),
        account_type=AccountType(payload.account_type),
        status=UserStatus.ACTIVE,
        last_login_at=datetime.now(UTC),
    )
    db.add(user)
    await db.flush()

    profile = await _initialize_new_user_records(
        db,
        user=user,
        display_name=payload.display_name,
        preferred_name=payload.preferred_name,
        date_of_birth=payload.date_of_birth,
        timezone_name=payload.timezone,
        preferred_language=payload.preferred_language,
        address=payload.address,
        emergency_contact=payload.emergency_contact,
        health_info=payload.health_info,
    )

    tokens = await _issue_session_tokens(
        db, user, profile, payload.device_id, is_new_user=True
    )
    await db.commit()
    return tokens


async def google_auth(
    db: AsyncSession, payload: GoogleAuthRequest, verifier: GoogleTokenVerifier
) -> AuthTokenResponse:
    claims = await verifier.verify_id_token(payload.id_token)
    google_sub = f"google:{claims.sub}"
    email_norm = claims.email.lower()

    stmt = select(User).where(or_(User.identity_sub == google_sub, User.email == email_norm))
    user = (await db.execute(stmt)).scalar_one_or_none()

    if user is not None:
        if user.status != UserStatus.ACTIVE:
            raise AppError(
                status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Account is inactive."
            )
        if not user.identity_sub:
            user.identity_sub = google_sub
        user.last_login_at = datetime.now(UTC)
        profile = await db.get(UserProfile, user.id)
        if profile is None:
            raise AppError(
                status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "User profile missing."
            )
        prefs = dict(profile.preferences_json or {})
        if (
            user.account_type == AccountType.ELDER
            and not bool(prefs.get("setup_completed", False))
            and payload.account_type == AccountType.CARETAKER.value
        ):
            user.account_type = AccountType.CARETAKER
            prefs["setup_completed"] = True
            profile.preferences_json = prefs
        tokens = await _issue_session_tokens(
            db, user, profile, payload.device_id, is_new_user=False
        )
        await db.commit()
        return tokens

    display_name = (payload.display_name or claims.name or email_norm.split("@")[0]).strip()
    user = User(
        email=email_norm,
        identity_sub=google_sub,
        account_type=AccountType(payload.account_type),
        status=UserStatus.ACTIVE,
        last_login_at=datetime.now(UTC),
    )
    db.add(user)
    await db.flush()

    profile = await _initialize_new_user_records(
        db,
        user=user,
        display_name=display_name,
        preferred_name=payload.preferred_name,
        date_of_birth=payload.date_of_birth,
        timezone_name=payload.timezone,
        preferred_language=payload.preferred_language,
        address=payload.address,
        emergency_contact=payload.emergency_contact,
        health_info=payload.health_info,
    )
    tokens = await _issue_session_tokens(
        db, user, profile, payload.device_id, is_new_user=True
    )
    await db.commit()
    return tokens


async def login_user(db: AsyncSession, payload: LoginRequest) -> AuthTokenResponse:
    ident = payload.identifier.strip()
    ident_lower = ident.lower()
    stmt = select(User).where(or_(User.email == ident_lower, User.phone_e164 == ident))
    user = (await db.execute(stmt)).scalar_one_or_none()

    if (
        user is None
        or not user.password_hash
        or user.status != UserStatus.ACTIVE
        or not verify_password(payload.password, user.password_hash)
    ):
        raise AppError(
            status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Invalid credentials or inactive account."
        )

    profile = await db.get(UserProfile, user.id)
    if profile is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "User profile missing.")

    user.last_login_at = datetime.now(UTC)
    tokens = await _issue_session_tokens(db, user, profile, payload.device_id)
    await db.commit()
    return tokens


async def refresh_session(
    db: AsyncSession, raw_refresh_token: str, device_id: str
) -> AuthTokenResponse:
    token_hash = hash_refresh_token(raw_refresh_token)
    stmt = select(RefreshToken).where(RefreshToken.token_hash == token_hash)
    stored = (await db.execute(stmt)).scalar_one_or_none()

    if stored is None:
        raise AppError(status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Invalid refresh token.")

    now = datetime.now(UTC)
    if stored.revoked_at is not None:
        # Refresh token reuse detected -> revoke entire session family.
        await db.execute(
            update(RefreshToken)
            .where(RefreshToken.session_id == stored.session_id, RefreshToken.revoked_at.is_(None))
            .values(revoked_at=now)
        )
        await db.commit()
        raise AppError(
            status.HTTP_401_UNAUTHORIZED,
            "TOKEN_REUSE_DETECTED",
            "Refresh token reuse detected; session revoked.",
        )

    expires_at = (
        stored.expires_at.replace(tzinfo=UTC)
        if stored.expires_at.tzinfo is None
        else stored.expires_at
    )
    if expires_at <= now or stored.device_id != device_id:
        stored.revoked_at = now
        await db.commit()
        raise AppError(status.HTTP_401_UNAUTHORIZED, "TOKEN_EXPIRED", "Refresh token expired.")

    user = await db.get(User, stored.user_id)
    profile = await db.get(UserProfile, stored.user_id)
    if user is None or profile is None or user.status != UserStatus.ACTIVE:
        raise AppError(status.HTTP_401_UNAUTHORIZED, "UNAUTHORIZED", "Account unavailable.")

    stored.revoked_at = now
    tokens = await _issue_session_tokens(
        db, user, profile, device_id, session_id=stored.session_id
    )
    await db.commit()
    return tokens


async def logout_device(db: AsyncSession, user_id: uuid.UUID, device_id: str) -> None:
    now = datetime.now(UTC)
    await db.execute(
        update(RefreshToken)
        .where(
            RefreshToken.user_id == user_id,
            RefreshToken.device_id == device_id,
            RefreshToken.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )
    await db.commit()
