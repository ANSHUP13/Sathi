import logging
import uuid
from datetime import UTC, datetime, timedelta
from typing import Any

import httpx
from fastapi import status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.idempotency import check_idempotency, store_idempotency
from app.core.permissions import ElderAccessContext, is_consent_granted
from app.infrastructure.database.models import (
    AuditLog,
    CareContact,
    CareRelationship,
    CareRelationshipStatus,
    ConsentType,
    EmergencyDispatch,
    EmergencyEvent,
    EmergencyStatus,
    EmergencyTriggerType,
    HealthProfile,
    Notification,
    NotificationChannel,
    NotificationStatus,
    User,
    UserProfile,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.sms.base import SMSProvider, get_sms_provider

logger = logging.getLogger(__name__)


def _serialize_dispatch(d: EmergencyDispatch) -> dict[str, Any]:
    ref = d.provider_ref or ""
    is_live = d.delivery_status == NotificationStatus.SENT and bool(ref) and not ref.startswith("sms_stub_")
    return {
        "channel": d.channel.value,
        "escalation_tier": d.escalation_tier,
        "delivery_status": d.delivery_status.value,
        "is_live_dispatch": is_live,
        "sent_at": d.sent_at,
        "acknowledged_at": d.acknowledged_at,
    }


def serialize_emergency(
    event: EmergencyEvent, dispatches: list[EmergencyDispatch]
) -> dict[str, Any]:
    return {
        "id": event.id,
        "elder_user_id": event.elder_user_id,
        "trigger_type": event.trigger_type.value,
        "location": event.location_json,
        "status": event.status.value,
        "acknowledged_by_user_id": event.acknowledged_by_user_id,
        "acknowledged_at": event.acknowledged_at,
        "resolved_at": event.resolved_at,
        "dispatches": [_serialize_dispatch(d) for d in dispatches],
        "created_at": event.created_at,
    }


async def _dispatch_to_tier(
    db: AsyncSession,
    *,
    event: EmergencyEvent,
    tier: int,
    sms_provider: SMSProvider | None = None,
    context_summary: str | None = None,
) -> list[EmergencyDispatch]:
    stmt = (
        select(CareContact)
        .where(
            CareContact.elder_user_id == event.elder_user_id,
            CareContact.is_emergency_contact.is_(True),
        )
        .order_by(CareContact.is_primary.desc(), CareContact.priority.asc())
    )
    contacts = list((await db.execute(stmt)).scalars().all())
    if tier == 1:
        targets = [c for c in contacts if c.is_primary] or contacts[:1]
    else:
        primary_ids = {c.id for c in contacts if c.is_primary}
        targets = [c for c in contacts if c.id not in primary_ids]
        if not targets and len(contacts) > 1:
            targets = contacts[1:]

    elder_user = await db.get(User, event.elder_user_id)
    elder_profile = await db.get(UserProfile, event.elder_user_id)
    health_profile = (
        await db.execute(
            select(HealthProfile).where(HealthProfile.elder_user_id == event.elder_user_id)
        )
    ).scalar_one_or_none()
    elder_name = elder_profile.display_name if elder_profile else "Saathi Elder"
    elder_phone = elder_user.phone_e164 if elder_user else None

    sms = sms_provider or get_sms_provider()
    now = datetime.now(UTC)
    created: list[EmergencyDispatch] = []
    for contact in targets:
        msg_parts = [f"SAATHI EMERGENCY ALERT (Tier {tier}): {elder_name} needs urgent help."]
        if elder_phone:
            msg_parts.append(f"Phone: {elder_phone}.")
        if health_profile and health_profile.medical_conditions_json:
            msg_parts.append(
                f"Conditions: {', '.join(health_profile.medical_conditions_json[:3])}."
            )
        if context_summary:
            msg_parts.append(f"Details: {context_summary[:240]}")
        alert_msg = " ".join(msg_parts)

        delivery_status = NotificationStatus.SENT
        provider_ref: str | None = None
        try:
            res = await sms.send_sms(
                to_phone_e164=contact.phone_e164,
                message=alert_msg,
            )
            provider_ref = res.provider_message_id
        except (httpx.HTTPError, RuntimeError, ValueError, KeyError) as exc:
            logger.warning("Emergency alert send failed for %s: %s", contact.phone_e164, exc)
            delivery_status = NotificationStatus.FAILED
            provider_ref = f"error:{type(exc).__name__}"

        dispatch = EmergencyDispatch(
            emergency_event_id=event.id,
            care_contact_id=contact.id,
            caretaker_user_id=contact.linked_user_id,
            channel=NotificationChannel.SMS,
            recipient_address=contact.phone_e164,
            escalation_tier=tier,
            delivery_status=delivery_status,
            provider_ref=provider_ref,
            sent_at=now if delivery_status == NotificationStatus.SENT else None,
        )
        db.add(dispatch)
        created.append(dispatch)

    # Create in-app Saathi SOS alert notifications for all linked caretakers (3-retry + in-app call escalation)
    notified_caretaker_ids: set[uuid.UUID] = {
        c.linked_user_id for c in targets if c.linked_user_id is not None
    }
    if tier == 1:
        active_rel_caretakers = (
            await db.execute(
                select(CareRelationship.caretaker_user_id).where(
                    CareRelationship.elder_user_id == event.elder_user_id,
                    CareRelationship.status == CareRelationshipStatus.ACTIVE,
                )
            )
        ).scalars().all()
        notified_caretaker_ids.update(active_rel_caretakers)

    sos_msg_parts = [f"{elder_name} triggered an SOS alert and needs urgent help."]
    if elder_phone:
        sos_msg_parts.append(f"Phone: {elder_phone}.")
    if context_summary:
        sos_msg_parts.append(context_summary[:200])
    sos_body = " ".join(sos_msg_parts)

    for caretaker_uid in notified_caretaker_ids:
        db.add(
            Notification(
                user_id=caretaker_uid,
                elder_user_id=event.elder_user_id,
                notification_type="sos_alert",
                channel=NotificationChannel.PUSH,
                title=f"🚨 SOS Alert: {elder_name}",
                body=sos_body,
                delivery_status=NotificationStatus.SENT,
                sent_at=now,
                payload_json={
                    "emergency_event_id": str(event.id),
                    "elder_user_id": str(event.elder_user_id),
                    "elder_name": elder_name,
                    "elder_phone": elder_phone,
                    "tier": tier,
                    "max_retries": 3,
                },
            )
        )

    db.add(
        AuditLog(
            actor_user_id=event.triggered_by_user_id,
            elder_user_id=event.elder_user_id,
            action=f"emergency_tier_{tier}_dispatched",
            resource_type="emergency_event",
            resource_id=event.id,
            details_json={"contacts_notified": len(created), "tier": tier},
        )
    )
    await db.flush()
    return created


async def trigger_emergency(
    db: AsyncSession,
    *,
    access: ElderAccessContext,
    trigger_type: EmergencyTriggerType,
    location: dict[str, Any] | None,
    idempotency_key: str | None,
    sms_provider: SMSProvider | None = None,
    context_summary: str | None = None,
) -> dict[str, Any]:
    req_dict = {
        "elder_id": str(access.elder_id),
        "trigger_type": trigger_type.value,
        "location": location,
    }
    cached = await check_idempotency(
        db,
        scope="emergency_trigger",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_dict,
    )
    if cached is not None:
        return cached[1]

    # Deduplicate active emergency within last 5 minutes
    five_min_ago = datetime.now(UTC) - timedelta(minutes=5)
    active_stmt = (
        select(EmergencyEvent)
        .where(
            EmergencyEvent.elder_user_id == access.elder_id,
            EmergencyEvent.status.in_(
                [
                    EmergencyStatus.TRIGGERED,
                    EmergencyStatus.NOTIFYING_PRIMARY,
                    EmergencyStatus.ESCALATED_SECONDARY,
                ]
            ),
            EmergencyEvent.created_at >= five_min_ago,
        )
        .order_by(EmergencyEvent.created_at.desc())
        .limit(1)
    )
    existing_active = (await db.execute(active_stmt)).scalar_one_or_none()
    if existing_active is not None:
        dispatches = list(
            (
                await db.execute(
                    select(EmergencyDispatch).where(
                        EmergencyDispatch.emergency_event_id == existing_active.id
                    )
                )
            )
            .scalars()
            .all()
        )
        return serialize_emergency(existing_active, dispatches)

    allow_location = await is_consent_granted(
        db, access.elder_id, ConsentType.EMERGENCY_LOCATION_SHARING
    )
    safe_location = location if allow_location else None

    event = EmergencyEvent(
        elder_user_id=access.elder_id,
        triggered_by_user_id=access.actor.user_id,
        trigger_type=trigger_type,
        location_json=safe_location,
        status=EmergencyStatus.NOTIFYING_PRIMARY,
        idempotency_key=idempotency_key or f"emg:{access.elder_id}:{uuid.uuid4()}",
    )
    db.add(event)
    await db.flush()

    dispatches = await _dispatch_to_tier(
        db,
        event=event,
        tier=1,
        sms_provider=sms_provider,
        context_summary=context_summary,
    )
    OutboxRepository(db).add_event(
        aggregate_type="emergency_event",
        aggregate_id=event.id,
        event_type="EmergencyTriggered",
        payload={
            "emergency_event_id": str(event.id),
            "elder_user_id": str(access.elder_id),
        },
    )

    body = serialize_emergency(event, dispatches)
    store_idempotency(
        db,
        scope="emergency_trigger",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_dict,
        response_status=status.HTTP_201_CREATED,
        response_body={
            **body,
            "id": str(body["id"]),
            "elder_user_id": str(body["elder_user_id"]),
            "created_at": body["created_at"].isoformat(),
            "dispatches": [
                {
                    **d,
                    "sent_at": d["sent_at"].isoformat() if d["sent_at"] else None,
                    "acknowledged_at": (
                        d["acknowledged_at"].isoformat() if d["acknowledged_at"] else None
                    ),
                }
                for d in body["dispatches"]
            ],
        },
    )
    await db.commit()
    return body


async def escalate_unacknowledged_emergency(
    db: AsyncSession,
    event_id: uuid.UUID,
    sms_provider: SMSProvider | None = None,
) -> EmergencyStatus | None:
    """Escalate to Tier 2 secondary contacts if event remains unacknowledged after 120s."""
    event = await db.get(EmergencyEvent, event_id)
    if event is None:
        return None
    if event.status not in (EmergencyStatus.TRIGGERED, EmergencyStatus.NOTIFYING_PRIMARY):
        return event.status

    event.status = EmergencyStatus.ESCALATED_SECONDARY
    await _dispatch_to_tier(db, event=event, tier=2, sms_provider=sms_provider)
    await db.commit()
    return event.status


async def _acknowledge_sos_notifications(
    db: AsyncSession, event_id: uuid.UUID, ack_at: datetime
) -> None:
    rows = list(
        (
            await db.execute(
                select(Notification).where(
                    Notification.notification_type == "sos_alert",
                    Notification.acknowledged_at.is_(None),
                )
            )
        )
        .scalars()
        .all()
    )
    event_id_str = str(event_id)
    for row in rows:
        if str((row.payload_json or {}).get("emergency_event_id") or "") == event_id_str:
            row.acknowledged_at = ack_at
            row.delivery_status = NotificationStatus.ACKNOWLEDGED


async def acknowledge_emergency(
    db: AsyncSession, access: ElderAccessContext, event_id: uuid.UUID
) -> dict[str, Any]:
    event = await db.get(EmergencyEvent, event_id)
    if event is None or event.elder_user_id != access.elder_id:
        raise AppError(
            status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Emergency event not found."
        )
    if event.status in (EmergencyStatus.RESOLVED, EmergencyStatus.CANCELLED_FALSE_ALARM):
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "INVALID_STATE_TRANSITION",
            "Cannot acknowledge a closed emergency event.",
        )

    now = datetime.now(UTC)
    event.status = EmergencyStatus.ACKNOWLEDGED
    event.acknowledged_by_user_id = access.actor.user_id
    event.acknowledged_at = now
    dispatches = list(
        (
            await db.execute(
                select(EmergencyDispatch).where(
                    EmergencyDispatch.emergency_event_id == event.id
                )
            )
        )
        .scalars()
        .all()
    )
    for d in dispatches:
        if d.caretaker_user_id == access.actor.user_id and d.acknowledged_at is None:
            d.acknowledged_at = now

    await _acknowledge_sos_notifications(db, event.id, now)
    await db.commit()
    await db.refresh(event)
    return serialize_emergency(event, dispatches)


async def resolve_emergency(
    db: AsyncSession,
    access: ElderAccessContext,
    event_id: uuid.UUID,
    *,
    false_alarm: bool = False,
    resolution_note: str | None = None,
) -> dict[str, Any]:
    event = await db.get(EmergencyEvent, event_id)
    if event is None or event.elder_user_id != access.elder_id:
        raise AppError(
            status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Emergency event not found."
        )
    event.status = (
        EmergencyStatus.CANCELLED_FALSE_ALARM if false_alarm else EmergencyStatus.RESOLVED
    )
    event.resolved_by_user_id = access.actor.user_id
    event.resolved_at = datetime.now(UTC)
    event.resolution_note = resolution_note
    await _acknowledge_sos_notifications(db, event.id, event.resolved_at)
    await db.commit()
    await db.refresh(event)
    dispatches = list(
        (
            await db.execute(
                select(EmergencyDispatch).where(
                    EmergencyDispatch.emergency_event_id == event.id
                )
            )
        )
        .scalars()
        .all()
    )
    return serialize_emergency(event, dispatches)
