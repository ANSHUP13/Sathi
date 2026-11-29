import uuid
from datetime import UTC, datetime

from fastapi import status
from sqlalchemy import or_, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.permissions import (
    ActorContext,
    ElderAccessContext,
    require_elder_self,
    require_permission,
)
from app.infrastructure.database.models import (
    DEFAULT_CARE_PERMISSIONS,
    AuditLog,
    CareContact,
    CareRelationship,
    CareRelationshipStatus,
    CareRole,
    HealthProfile,
    User,
    UserProfile,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.modules.care_network.schemas import (
    CareContactInput,
    CareContactPatch,
    CareContactResponse,
    CareRelationshipResponse,
    CreateCareInvitationRequest,
    ElderDetailsPatch,
    ElderDetailsResponse,
    LinkedElderResponse,
    LinkElderRequest,
    UpdateCarePermissionsRequest,
    UpdateLinkedElderRequest,
)


def _serialize_relationship(row: CareRelationship) -> CareRelationshipResponse:
    return CareRelationshipResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        caretaker_user_id=row.caretaker_user_id,
        invited_contact=row.invited_contact,
        relationship=row.relationship,
        role=row.role.value,
        status=row.status.value,
        permissions=row.permissions_json,
        created_at=row.created_at,
    )


def _serialize_contact(row: CareContact) -> CareContactResponse:
    return CareContactResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        name=row.name,
        relationship=row.relationship,
        phone_e164=row.phone_e164,
        priority=row.priority,
        is_primary=row.is_primary,
        is_emergency_contact=row.is_emergency_contact,
    )


async def _ensure_no_active_primary(
    db: AsyncSession, elder_id: uuid.UUID, exclude_id: uuid.UUID | None = None
) -> None:
    stmt = select(CareRelationship).where(
        CareRelationship.elder_user_id == elder_id,
        CareRelationship.role == CareRole.PRIMARY_CARETAKER,
        CareRelationship.status == CareRelationshipStatus.ACTIVE,
    )
    if exclude_id is not None:
        stmt = stmt.where(CareRelationship.id != exclude_id)
    if (await db.execute(stmt)).scalar_one_or_none() is not None:
        raise AppError(
            status.HTTP_409_CONFLICT,
            "CONFLICT",
            "An active primary caretaker already exists for this elder.",
        )


async def list_relationships(
    db: AsyncSession, access: ElderAccessContext
) -> list[CareRelationshipResponse]:
    stmt = (
        select(CareRelationship)
        .where(
            CareRelationship.elder_user_id == access.elder_id,
            CareRelationship.status != CareRelationshipStatus.REVOKED,
        )
        .order_by(CareRelationship.created_at.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return [_serialize_relationship(r) for r in rows]


async def create_invitation(
    db: AsyncSession, access: ElderAccessContext, payload: CreateCareInvitationRequest
) -> CareRelationshipResponse:
    require_permission(access, "can_manage_contacts")

    contact_norm = payload.invited_contact.strip()
    contact_lower = contact_norm.lower()
    target_role = CareRole(payload.role)
    if target_role == CareRole.PRIMARY_CARETAKER:
        await _ensure_no_active_primary(db, access.elder_id)

    matched_user = (
        await db.execute(
            select(User).where(or_(User.email == contact_lower, User.phone_e164 == contact_norm))
        )
    ).scalar_one_or_none()

    if matched_user is not None and matched_user.id == access.elder_id:
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "VALIDATION_ERROR",
            "Elder cannot be invited as their own caretaker.",
        )

    if matched_user is not None:
        dup_stmt = select(CareRelationship).where(
            CareRelationship.elder_user_id == access.elder_id,
            CareRelationship.caretaker_user_id == matched_user.id,
            CareRelationship.status.in_(
                [CareRelationshipStatus.PENDING, CareRelationshipStatus.ACTIVE]
            ),
        )
        if (await db.execute(dup_stmt)).scalar_one_or_none() is not None:
            raise AppError(
                status.HTTP_409_CONFLICT,
                "CONFLICT",
                "An active or pending invitation already exists for this user.",
            )

    perms = (
        payload.permissions.model_dump()
        if payload.permissions is not None
        else dict(DEFAULT_CARE_PERMISSIONS)
    )
    rel = CareRelationship(
        elder_user_id=access.elder_id,
        caretaker_user_id=matched_user.id if matched_user else None,
        invited_contact=contact_lower if "@" in contact_norm else contact_norm,
        relationship=payload.relationship,
        role=target_role,
        status=CareRelationshipStatus.PENDING,
        permissions_json=perms,
        invited_by_user_id=access.actor.user_id,
    )
    db.add(rel)
    await db.flush()

    OutboxRepository(db).add_event(
        aggregate_type="care_relationship",
        aggregate_id=rel.id,
        event_type="CaregiverInvited",
        payload={
            "relationship_id": str(rel.id),
            "elder_user_id": str(access.elder_id),
            "invited_contact": rel.invited_contact,
            "role": rel.role.value,
        },
    )
    await db.commit()
    await db.refresh(rel)
    return _serialize_relationship(rel)


async def list_my_invitations(
    db: AsyncSession, actor: ActorContext
) -> list[CareRelationshipResponse]:
    user = await db.get(User, actor.user_id)
    if user is None:
        return []
    filters = [CareRelationship.caretaker_user_id == user.id]
    if user.email:
        filters.append(CareRelationship.invited_contact == user.email.lower())
    if user.phone_e164:
        filters.append(CareRelationship.invited_contact == user.phone_e164)

    stmt = select(CareRelationship).where(
        CareRelationship.status == CareRelationshipStatus.PENDING,
        or_(*filters),
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return [_serialize_relationship(r) for r in rows]


async def respond_to_invitation(
    db: AsyncSession, actor: ActorContext, invitation_id: uuid.UUID, accept: bool
) -> CareRelationshipResponse:
    rel = await db.get(CareRelationship, invitation_id)
    user = await db.get(User, actor.user_id)
    if rel is None or user is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Invitation not found.")

    matches_contact = (
        (rel.caretaker_user_id == user.id)
        or (user.email and rel.invited_contact == user.email.lower())
        or (user.phone_e164 and rel.invited_contact == user.phone_e164)
    )
    if not matches_contact or rel.elder_user_id == user.id:
        raise AppError(status.HTTP_403_FORBIDDEN, "FORBIDDEN", "Cannot respond to this invitation.")

    if rel.status != CareRelationshipStatus.PENDING:
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "INVALID_STATE_TRANSITION",
            f"Invitation is already {rel.status.value}.",
        )

    if accept and rel.role == CareRole.PRIMARY_CARETAKER:
        await _ensure_no_active_primary(db, rel.elder_user_id, exclude_id=rel.id)

    now = datetime.now(UTC)
    rel.caretaker_user_id = user.id
    rel.responded_at = now
    rel.status = (
        CareRelationshipStatus.ACTIVE if accept else CareRelationshipStatus.DECLINED
    )

    if accept:
        OutboxRepository(db).add_event(
            aggregate_type="care_relationship",
            aggregate_id=rel.id,
            event_type="CaregiverAcceptedInvitation",
            payload={
                "relationship_id": str(rel.id),
                "elder_user_id": str(rel.elder_user_id),
                "caretaker_user_id": str(user.id),
            },
        )
    await db.commit()
    await db.refresh(rel)
    return _serialize_relationship(rel)


async def update_permissions(
    db: AsyncSession,
    access: ElderAccessContext,
    relationship_id: uuid.UUID,
    payload: UpdateCarePermissionsRequest,
) -> CareRelationshipResponse:
    require_elder_self(access)
    rel = await db.get(CareRelationship, relationship_id)
    if rel is None or rel.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Relationship not found.")

    if payload.role is not None:
        new_role = CareRole(payload.role)
        if (
            new_role == CareRole.PRIMARY_CARETAKER
            and rel.status == CareRelationshipStatus.ACTIVE
        ):
            await _ensure_no_active_primary(db, access.elder_id, exclude_id=rel.id)
        rel.role = new_role

    if payload.permissions is not None:
        rel.permissions_json = payload.permissions.model_dump()

    db.add(
        AuditLog(
            actor_user_id=access.actor.user_id,
            elder_user_id=access.elder_id,
            action="care_permissions_updated",
            resource_type="care_relationship",
            resource_id=rel.id,
            details_json={"role": rel.role.value, "permissions": rel.permissions_json},
        )
    )
    await db.commit()
    await db.refresh(rel)
    return _serialize_relationship(rel)


async def revoke_relationship(
    db: AsyncSession, access: ElderAccessContext, relationship_id: uuid.UUID
) -> None:
    require_elder_self(access)
    rel = await db.get(CareRelationship, relationship_id)
    if rel is None or rel.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Relationship not found.")

    rel.status = CareRelationshipStatus.REVOKED
    rel.revoked_at = datetime.now(UTC)
    db.add(
        AuditLog(
            actor_user_id=access.actor.user_id,
            elder_user_id=access.elder_id,
            action="care_relationship_revoked",
            resource_type="care_relationship",
            resource_id=rel.id,
        )
    )
    await db.commit()


async def list_contacts(
    db: AsyncSession, access: ElderAccessContext
) -> list[CareContactResponse]:
    stmt = (
        select(CareContact)
        .where(CareContact.elder_user_id == access.elder_id)
        .order_by(CareContact.is_primary.desc(), CareContact.priority.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return [_serialize_contact(r) for r in rows]


async def create_contact(
    db: AsyncSession, access: ElderAccessContext, payload: CareContactInput
) -> CareContactResponse:
    require_permission(access, "can_manage_contacts")

    dup_priority = (
        await db.execute(
            select(CareContact).where(
                CareContact.elder_user_id == access.elder_id,
                CareContact.priority == payload.priority,
            )
        )
    ).scalar_one_or_none()
    if dup_priority is not None:
        raise AppError(
            status.HTTP_409_CONFLICT,
            "CONFLICT",
            f"Priority {payload.priority} is already assigned to another care contact.",
        )

    if payload.is_primary:
        await db.execute(
            update(CareContact)
            .where(CareContact.elder_user_id == access.elder_id, CareContact.is_primary.is_(True))
            .values(is_primary=False)
        )

    contact = CareContact(
        elder_user_id=access.elder_id,
        name=payload.name,
        relationship=payload.relationship,
        phone_e164=payload.phone_e164,
        priority=payload.priority,
        is_primary=payload.is_primary,
        is_emergency_contact=payload.is_emergency_contact,
    )
    db.add(contact)
    await db.commit()
    await db.refresh(contact)
    return _serialize_contact(contact)


async def update_contact(
    db: AsyncSession,
    access: ElderAccessContext,
    contact_id: uuid.UUID,
    payload: CareContactPatch,
) -> CareContactResponse:
    require_permission(access, "can_manage_contacts")
    contact = await db.get(CareContact, contact_id)
    if contact is None or contact.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Care contact not found.")

    updates = payload.model_dump(exclude_unset=True)
    if "priority" in updates and updates["priority"] != contact.priority:
        dup_priority = (
            await db.execute(
                select(CareContact).where(
                    CareContact.elder_user_id == access.elder_id,
                    CareContact.priority == updates["priority"],
                    CareContact.id != contact.id,
                )
            )
        ).scalar_one_or_none()
        if dup_priority is not None:
            raise AppError(
                status.HTTP_409_CONFLICT,
                "CONFLICT",
                f"Priority {updates['priority']} is already assigned to another care contact.",
            )

    if updates.get("is_primary") is True:
        await db.execute(
            update(CareContact)
            .where(
                CareContact.elder_user_id == access.elder_id,
                CareContact.id != contact.id,
                CareContact.is_primary.is_(True),
            )
            .values(is_primary=False)
        )

    for key, value in updates.items():
        setattr(contact, key, value)
    await db.commit()
    await db.refresh(contact)
    return _serialize_contact(contact)


async def delete_contact(
    db: AsyncSession, access: ElderAccessContext, contact_id: uuid.UUID
) -> None:
    require_permission(access, "can_manage_contacts")
    contact = await db.get(CareContact, contact_id)
    if contact is None or contact.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Care contact not found.")
    remaining = list(
        (
            await db.execute(
                select(CareContact.id).where(CareContact.elder_user_id == access.elder_id)
            )
        )
        .scalars()
        .all()
    )
    if len(remaining) <= 1:
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "VALIDATION_ERROR",
            "At least one emergency contact is required.",
        )
    await db.delete(contact)
    await db.commit()


async def list_my_linked_elders(
    db: AsyncSession, actor: ActorContext
) -> list[LinkedElderResponse]:
    user = await db.get(User, actor.user_id)
    if user is None:
        return []

    # Auto-link elders who listed this caretaker's phone in their CareContacts
    if user.phone_e164:
        contact_stmt = select(CareContact).where(CareContact.phone_e164 == user.phone_e164)
        matched_contacts = list((await db.execute(contact_stmt)).scalars().all())
        created_any = False
        for contact in matched_contacts:
            if contact.elder_user_id == user.id:
                continue
            existing_rel = (
                await db.execute(
                    select(CareRelationship).where(
                        CareRelationship.elder_user_id == contact.elder_user_id,
                        CareRelationship.caretaker_user_id == user.id,
                    )
                )
            ).scalar_one_or_none()
            if existing_rel is None:
                perms = dict(DEFAULT_CARE_PERMISSIONS)
                perms["can_view_wellness"] = True
                perms["can_manage_health"] = True
                perms["can_manage_schedules"] = True
                perms["can_manage_contacts"] = True
                perms["can_receive_emergency"] = True
                db.add(
                    CareRelationship(
                        elder_user_id=contact.elder_user_id,
                        caretaker_user_id=user.id,
                        invited_contact=user.phone_e164,
                        relationship=contact.relationship,
                        role=CareRole.PRIMARY_CARETAKER
                        if contact.is_primary
                        else CareRole.FAMILY_MEMBER,
                        status=CareRelationshipStatus.ACTIVE,
                        permissions_json=perms,
                        invited_by_user_id=contact.elder_user_id,
                        responded_at=datetime.now(UTC),
                    )
                )
                created_any = True
        if created_any:
            await db.commit()

    rel_stmt = (
        select(CareRelationship)
        .where(
            CareRelationship.caretaker_user_id == user.id,
            CareRelationship.status == CareRelationshipStatus.ACTIVE,
        )
        .order_by(CareRelationship.created_at.asc())
    )
    rels = list((await db.execute(rel_stmt)).scalars().all())
    if not rels:
        return []

    elder_ids = [rel.elder_user_id for rel in rels]
    elder_users = {
        u.id: u
        for u in (await db.execute(select(User).where(User.id.in_(elder_ids)))).scalars().all()
    }
    elder_profiles = {
        p.user_id: p
        for p in (
            await db.execute(select(UserProfile).where(UserProfile.user_id.in_(elder_ids)))
        )
        .scalars()
        .all()
    }

    results: list[LinkedElderResponse] = []
    for rel in rels:
        elder_user = elder_users.get(rel.elder_user_id)
        elder_profile = elder_profiles.get(rel.elder_user_id)
        city_val = None
        if elder_profile and elder_profile.address_json:
            city_val = elder_profile.address_json.get("city")
        results.append(
            LinkedElderResponse(
                relationship_id=rel.id,
                elder_user_id=rel.elder_user_id,
                elder_name=elder_profile.display_name if elder_profile else "Elder",
                elder_phone=elder_user.phone_e164 if elder_user else None,
                preferred_language=(
                    elder_profile.preferred_language if elder_profile else "hi-IN"
                ),
                city=str(city_val) if city_val else None,
                relationship=rel.relationship,
                role=rel.role.value,
                permissions=rel.permissions_json,
            )
        )
    return results


async def get_elder_details(
    db: AsyncSession, access: ElderAccessContext
) -> ElderDetailsResponse:
    if not access.is_elder_self:
        require_permission(access, "can_view_wellness")
    profile = await db.get(UserProfile, access.elder_id)
    health = (
        await db.execute(
            select(HealthProfile).where(HealthProfile.elder_user_id == access.elder_id)
        )
    ).scalar_one_or_none()
    prefs = (profile.preferences_json or {}) if profile else {}
    addr = (profile.address_json or {}) if profile else {}
    hosp = (health.preferred_hospital_json or {}) if health else {}
    return ElderDetailsResponse(
        elder_user_id=access.elder_id,
        display_name=profile.display_name if profile else "",
        preferred_name=profile.preferred_name if profile else None,
        preferred_language=profile.preferred_language if profile else "hi-IN",
        age=prefs.get("age") if isinstance(prefs.get("age"), int) else None,
        city=addr.get("city"),
        living_situation=prefs.get("living_situation"),
        interests=list(prefs.get("preferred_topics") or []),
        medical_conditions=list(health.medical_conditions_json or []) if health else [],
        allergies=list(health.allergies_json or []) if health else [],
        preferred_hospital_name=hosp.get("name"),
        health_notes=health.notes if health else None,
    )


async def update_elder_details(
    db: AsyncSession, access: ElderAccessContext, payload: ElderDetailsPatch
) -> ElderDetailsResponse:
    if not access.is_elder_self:
        require_permission(access, "can_manage_health")
    profile = await db.get(UserProfile, access.elder_id)
    if profile is None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Elder profile not found.")

    if payload.display_name is not None and payload.display_name.strip():
        profile.display_name = payload.display_name.strip()
    if payload.preferred_name is not None:
        profile.preferred_name = payload.preferred_name.strip() or None
    if payload.preferred_language is not None:
        profile.preferred_language = payload.preferred_language

    addr = dict(profile.address_json or {})
    if payload.city is not None:
        clean_city = payload.city.strip()
        if clean_city:
            addr["city"] = clean_city
        else:
            addr.pop("city", None)
    profile.address_json = addr

    prefs = dict(profile.preferences_json or {})
    if payload.age is not None:
        prefs["age"] = payload.age
    if payload.living_situation is not None:
        clean_ls = payload.living_situation.strip()
        if clean_ls:
            prefs["living_situation"] = clean_ls
        else:
            prefs.pop("living_situation", None)
    if payload.interests is not None:
        prefs["preferred_topics"] = [i.strip() for i in payload.interests if i.strip()]
    profile.preferences_json = prefs

    health = (
        await db.execute(
            select(HealthProfile).where(HealthProfile.elder_user_id == access.elder_id)
        )
    ).scalar_one_or_none()
    if health is None:
        health = HealthProfile(elder_user_id=access.elder_id)
        db.add(health)

    if payload.medical_conditions is not None:
        health.medical_conditions_json = [
            c.strip() for c in payload.medical_conditions if c.strip()
        ]
    if payload.allergies is not None:
        health.allergies_json = [a.strip() for a in payload.allergies if a.strip()]
    if payload.preferred_hospital_name is not None:
        clean_hosp = payload.preferred_hospital_name.strip()
        health.preferred_hospital_json = {"name": clean_hosp} if clean_hosp else {}
    if payload.health_notes is not None:
        health.notes = payload.health_notes.strip() or None

    await db.commit()
    return await get_elder_details(db, access)


async def link_elder_by_contact(
    db: AsyncSession, actor: ActorContext, payload: "LinkElderRequest"
) -> LinkedElderResponse:
    raw = payload.elder_contact.strip()
    digits = "".join(ch for ch in raw if ch.isdigit())
    normalized_phone = (
        raw if raw.startswith("+") else (f"+91{digits}" if len(digits) == 10 else raw)
    )
    normalized_email = raw.lower()

    elder_user = (
        await db.execute(
            select(User).where(
                or_(User.email == normalized_email, User.phone_e164 == normalized_phone)
            )
        )
    ).scalar_one_or_none()
    if elder_user is None:
        raise AppError(
            status.HTTP_404_NOT_FOUND,
            "RESOURCE_NOT_FOUND",
            "No elder account found with that phone or email.",
        )
    if elder_user.id == actor.user_id:
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "VALIDATION_ERROR",
            "You cannot link your own account as an elder.",
        )

    existing = (
        await db.execute(
            select(CareRelationship).where(
                CareRelationship.elder_user_id == elder_user.id,
                CareRelationship.caretaker_user_id == actor.user_id,
            )
        )
    ).scalar_one_or_none()

    if existing is None:
        has_primary = (
            await db.execute(
                select(CareRelationship).where(
                    CareRelationship.elder_user_id == elder_user.id,
                    CareRelationship.role == CareRole.PRIMARY_CARETAKER,
                    CareRelationship.status == CareRelationshipStatus.ACTIVE,
                )
            )
        ).scalar_one_or_none()
        perms = dict(DEFAULT_CARE_PERMISSIONS)
        perms["can_view_wellness"] = True
        perms["can_manage_health"] = True
        perms["can_manage_schedules"] = True
        perms["can_manage_contacts"] = True
        perms["can_receive_emergency"] = True

        existing = CareRelationship(
            elder_user_id=elder_user.id,
            caretaker_user_id=actor.user_id,
            invited_contact=normalized_email if "@" in raw else normalized_phone,
            relationship=payload.relationship.strip(),
            role=CareRole.FAMILY_MEMBER if has_primary else CareRole.PRIMARY_CARETAKER,
            status=CareRelationshipStatus.ACTIVE,
            permissions_json=perms,
            invited_by_user_id=actor.user_id,
            responded_at=datetime.now(UTC),
        )
        db.add(existing)
    else:
        existing.status = CareRelationshipStatus.ACTIVE
        existing.relationship = payload.relationship.strip()
        existing.responded_at = datetime.now(UTC)
        merged_perms = dict(existing.permissions_json or DEFAULT_CARE_PERMISSIONS)
        merged_perms["can_view_wellness"] = True
        merged_perms["can_manage_health"] = True
        merged_perms["can_manage_schedules"] = True
        merged_perms["can_manage_contacts"] = True
        merged_perms["can_receive_emergency"] = True
        existing.permissions_json = merged_perms

    await db.commit()
    await db.refresh(existing)

    elder_profile = await db.get(UserProfile, elder_user.id)
    city_val = (
        elder_profile.address_json.get("city")
        if elder_profile and elder_profile.address_json
        else None
    )
    return LinkedElderResponse(
        relationship_id=existing.id,
        elder_user_id=elder_user.id,
        elder_name=elder_profile.display_name if elder_profile else "Elder",
        elder_phone=elder_user.phone_e164,
        preferred_language=elder_profile.preferred_language if elder_profile else "hi-IN",
        city=str(city_val) if city_val else None,
        relationship=existing.relationship,
        role=existing.role.value,
        permissions=existing.permissions_json,
    )


async def update_my_linked_elder(
    db: AsyncSession,
    actor: ActorContext,
    relationship_id: uuid.UUID,
    payload: UpdateLinkedElderRequest,
) -> LinkedElderResponse:
    rel = await db.get(CareRelationship, relationship_id)
    if (
        rel is None
        or rel.caretaker_user_id != actor.user_id
        or rel.status != CareRelationshipStatus.ACTIVE
    ):
        raise AppError(
            status.HTTP_404_NOT_FOUND,
            "RESOURCE_NOT_FOUND",
            "Linked elder relationship not found.",
        )

    rel.relationship = payload.relationship.strip()
    await db.commit()
    await db.refresh(rel)

    elder_user = await db.get(User, rel.elder_user_id)
    elder_profile = await db.get(UserProfile, rel.elder_user_id)
    city_val = (
        elder_profile.address_json.get("city")
        if elder_profile and elder_profile.address_json
        else None
    )
    return LinkedElderResponse(
        relationship_id=rel.id,
        elder_user_id=rel.elder_user_id,
        elder_name=elder_profile.display_name if elder_profile else "Elder",
        elder_phone=elder_user.phone_e164 if elder_user else None,
        preferred_language=elder_profile.preferred_language if elder_profile else "hi-IN",
        city=str(city_val) if city_val else None,
        relationship=rel.relationship,
        role=rel.role.value,
        permissions=rel.permissions_json,
    )
