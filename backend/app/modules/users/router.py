from datetime import UTC, date, datetime
from typing import Any

from fastapi import APIRouter, Depends, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.permissions import ActorContext, get_current_actor
from app.infrastructure.database.models import (
    CareContact,
    ConsentType,
    HealthProfile,
    MemoryType,
    RefreshToken,
    User,
    UserConsent,
    UserMemory,
    UserProfile,
    UserStatus,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.database.session import get_db
from app.modules.identity.schemas import (
    EmergencyContactRegistrationInput,
    UserProfileResponse,
)

router = APIRouter(prefix="/users", tags=["Users & Consent"])


class UpdateUserProfileRequest(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=120)
    preferred_name: str | None = Field(default=None, max_length=80)
    date_of_birth: date | None = None
    timezone: str | None = Field(default=None, max_length=64)
    preferred_language: str | None = Field(default=None, max_length=16)
    address: dict[str, Any] | None = None


class PreferencesPayload(BaseModel):
    font_scale: float | None = Field(default=None, ge=1.0, le=2.0)
    voice_speed: float | None = Field(default=None, ge=0.75, le=1.25)
    preferred_topics: list[str] | None = None
    age: int | None = Field(default=None, ge=1, le=120)
    education: str | None = Field(default=None, max_length=120)
    living_situation: str | None = Field(default=None, max_length=120)
    setup_completed: bool | None = None


class ElderSetupRequest(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=120)
    age: int = Field(ge=1, le=120)
    education: str | None = Field(default=None, max_length=120)
    preferred_name: str | None = Field(default=None, max_length=80)
    preferred_language: str = Field(default="hi-IN", max_length=16)
    city: str | None = Field(default=None, max_length=120)
    living_situation: str | None = Field(default=None, max_length=120)
    medical_conditions: list[str] = Field(default_factory=list)
    allergies: list[str] = Field(default_factory=list)
    preferred_hospital_name: str | None = Field(default=None, max_length=160)
    health_notes: str | None = Field(default=None, max_length=500)
    interests: list[str] = Field(default_factory=list)
    emergency_contact: EmergencyContactRegistrationInput
    allow_ai_voice_calls: bool = True


class ElderProfileBundleResponse(BaseModel):
    display_name: str
    email: str | None = None
    phone_e164: str | None = None
    age: int | None = None
    education: str | None = None
    preferred_name: str | None = None
    preferred_language: str = "hi-IN"
    city: str | None = None
    living_situation: str | None = None
    medical_conditions: list[str] = Field(default_factory=list)
    allergies: list[str] = Field(default_factory=list)
    preferred_hospital_name: str | None = None
    health_notes: str | None = None
    interests: list[str] = Field(default_factory=list)
    emergency_contact: EmergencyContactRegistrationInput | None = None
    allow_ai_voice_calls: bool = False
    setup_completed: bool = False


async def _load_user_and_profile(
    db: AsyncSession, actor: ActorContext
) -> tuple[User, UserProfile]:
    user = await db.get(User, actor.user_id)
    profile = await db.get(UserProfile, actor.user_id)
    if user is None or profile is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "User profile not found.")
    return user, profile


def _serialize_profile(user: User, profile: UserProfile) -> UserProfileResponse:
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


@router.get("/me", response_model=UserProfileResponse)
async def get_me(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> UserProfileResponse:
    user, profile = await _load_user_and_profile(db, actor)
    return _serialize_profile(user, profile)


@router.patch("/me", response_model=UserProfileResponse)
async def update_me(
    payload: UpdateUserProfileRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> UserProfileResponse:
    user, profile = await _load_user_and_profile(db, actor)
    updates = payload.model_dump(exclude_unset=True)
    if "address" in updates:
        profile.address_json = updates.pop("address") or {}
    for field_name, value in updates.items():
        setattr(profile, field_name, value)
    await db.commit()
    await db.refresh(profile)
    return _serialize_profile(user, profile)


@router.delete("/me", status_code=status.HTTP_202_ACCEPTED)
async def delete_me(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> Response:
    user, _ = await _load_user_and_profile(db, actor)
    now = datetime.now(UTC)
    user.status = UserStatus.DELETED
    user.deleted_at = now
    await db.execute(
        update(RefreshToken)
        .where(RefreshToken.user_id == user.id, RefreshToken.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    OutboxRepository(db).add_event(
        aggregate_type="user",
        aggregate_id=user.id,
        event_type="UserDeletionRequested",
        payload={"user_id": str(user.id), "requested_at": now.isoformat()},
    )
    await db.commit()
    return Response(status_code=status.HTTP_202_ACCEPTED)


@router.get("/me/preferences", response_model=PreferencesPayload)
async def get_my_preferences(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> PreferencesPayload:
    _, profile = await _load_user_and_profile(db, actor)
    return PreferencesPayload(**profile.preferences_json)


@router.patch("/me/preferences", response_model=PreferencesPayload)
async def update_my_preferences(
    payload: PreferencesPayload,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> PreferencesPayload:
    _, profile = await _load_user_and_profile(db, actor)
    merged = dict(profile.preferences_json)
    merged.update(payload.model_dump(exclude_unset=True))
    profile.preferences_json = merged
    await db.commit()
    return PreferencesPayload(**merged)


@router.get("/me/elder-setup", response_model=ElderProfileBundleResponse)
async def get_elder_profile_bundle(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> ElderProfileBundleResponse:
    user, profile = await _load_user_and_profile(db, actor)
    prefs = dict(profile.preferences_json or {})
    address = dict(profile.address_json or {})

    health = (
        await db.execute(select(HealthProfile).where(HealthProfile.elder_user_id == user.id))
    ).scalar_one_or_none()
    contact = (
        await db.execute(
            select(CareContact)
            .where(CareContact.elder_user_id == user.id)
            .order_by(
                CareContact.is_emergency_contact.desc(),
                CareContact.is_primary.desc(),
                CareContact.priority.asc(),
            )
            .limit(1)
        )
    ).scalar_one_or_none()
    consent = (
        await db.execute(
            select(UserConsent).where(
                UserConsent.user_id == user.id,
                UserConsent.consent_type == ConsentType.AI_VOICE_CALLS,
            )
        )
    ).scalar_one_or_none()

    hospital_name = (
        str(health.preferred_hospital_json.get("name"))
        if health and health.preferred_hospital_json.get("name")
        else None
    )
    return ElderProfileBundleResponse(
        display_name=profile.display_name,
        email=user.email,
        phone_e164=user.phone_e164,
        age=prefs.get("age"),
        education=prefs.get("education"),
        preferred_name=profile.preferred_name,
        preferred_language=profile.preferred_language,
        city=address.get("city"),
        living_situation=prefs.get("living_situation"),
        medical_conditions=list(health.medical_conditions_json) if health else [],
        allergies=list(health.allergies_json) if health else [],
        preferred_hospital_name=hospital_name,
        health_notes=health.notes if health else None,
        interests=list(prefs.get("preferred_topics") or []),
        emergency_contact=(
            EmergencyContactRegistrationInput(
                name=contact.name,
                relationship=contact.relationship,
                phone_e164=contact.phone_e164,
            )
            if contact is not None
            else None
        ),
        allow_ai_voice_calls=bool(consent and consent.granted),
        setup_completed=bool(prefs.get("setup_completed", False)),
    )


@router.post("/me/elder-setup", response_model=UserProfileResponse)
async def complete_elder_setup(
    payload: ElderSetupRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> UserProfileResponse:
    user, profile = await _load_user_and_profile(db, actor)

    if payload.display_name is not None and payload.display_name.strip():
        profile.display_name = payload.display_name.strip()
    if payload.preferred_name is not None:
        profile.preferred_name = payload.preferred_name.strip() or None
    profile.preferred_language = payload.preferred_language

    address = dict(profile.address_json or {})
    if payload.city is not None:
        clean_city = payload.city.strip()
        if clean_city:
            address["city"] = clean_city
        else:
            address.pop("city", None)
    profile.address_json = address

    prefs = dict(profile.preferences_json or {})
    prefs["age"] = payload.age
    if payload.education is not None and payload.education.strip():
        prefs["education"] = payload.education.strip()
    else:
        prefs.pop("education", None)
    if payload.living_situation is not None and payload.living_situation.strip():
        prefs["living_situation"] = payload.living_situation.strip()
    else:
        prefs.pop("living_situation", None)
    clean_interests = [i.strip() for i in payload.interests if i.strip()]
    prefs["preferred_topics"] = clean_interests
    prefs["setup_completed"] = True
    profile.preferences_json = prefs

    primary_stmt = (
        select(CareContact)
        .where(CareContact.elder_user_id == user.id, CareContact.priority == 1)
        .limit(1)
    )
    contact = (await db.execute(primary_stmt)).scalar_one_or_none()
    if contact is None:
        db.add(
            CareContact(
                elder_user_id=user.id,
                name=payload.emergency_contact.name.strip(),
                relationship=payload.emergency_contact.relationship.strip(),
                phone_e164=payload.emergency_contact.phone_e164.strip(),
                priority=1,
                is_primary=True,
                is_emergency_contact=True,
            )
        )
    else:
        contact.name = payload.emergency_contact.name.strip()
        contact.relationship = payload.emergency_contact.relationship.strip()
        contact.phone_e164 = payload.emergency_contact.phone_e164.strip()
        contact.is_primary = True
        contact.is_emergency_contact = True

    health_stmt = select(HealthProfile).where(HealthProfile.elder_user_id == user.id)
    health = (await db.execute(health_stmt)).scalar_one_or_none()
    if health is None:
        health = HealthProfile(elder_user_id=user.id)
        db.add(health)
    health.medical_conditions_json = [c.strip() for c in payload.medical_conditions if c.strip()]
    health.allergies_json = [a.strip() for a in payload.allergies if a.strip()]
    health.preferred_hospital_json = (
        {"name": payload.preferred_hospital_name.strip()}
        if payload.preferred_hospital_name and payload.preferred_hospital_name.strip()
        else {}
    )
    health.notes = payload.health_notes.strip() if payload.health_notes else None

    existing_interest_stmt = select(UserMemory).where(
        UserMemory.elder_user_id == user.id,
        UserMemory.memory_type == MemoryType.INTEREST,
        UserMemory.source == "setup_onboarding",
    )
    existing_interests = {
        m.memory_content: m for m in (await db.execute(existing_interest_stmt)).scalars().all()
    }
    desired_contents = {f"Elder interest: {topic}" for topic in clean_interests[:5]}
    for content, row in existing_interests.items():
        if content not in desired_contents:
            await db.delete(row)
    for content in desired_contents:
        if content not in existing_interests:
            db.add(
                UserMemory(
                    elder_user_id=user.id,
                    memory_type=MemoryType.INTEREST,
                    memory_content=content,
                    source="setup_onboarding",
                )
            )

    consent_stmt = select(UserConsent).where(
        UserConsent.user_id == user.id,
        UserConsent.consent_type == ConsentType.AI_VOICE_CALLS,
    )
    consent = (await db.execute(consent_stmt)).scalar_one_or_none()
    now = datetime.now(UTC)
    if consent is None:
        consent = UserConsent(user_id=user.id, consent_type=ConsentType.AI_VOICE_CALLS)
        db.add(consent)
    consent.granted = payload.allow_ai_voice_calls
    if payload.allow_ai_voice_calls:
        consent.granted_at = now
        consent.revoked_at = None
    else:
        consent.revoked_at = now

    OutboxRepository(db).add_event(
        aggregate_type="user",
        aggregate_id=user.id,
        event_type="ElderProfileSetupCompleted",
        payload={"user_id": str(user.id), "age": payload.age},
    )
    await db.commit()
    await db.refresh(profile)
    return _serialize_profile(user, profile)
