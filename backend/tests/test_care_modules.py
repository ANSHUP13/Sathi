import uuid
from datetime import UTC, datetime, timedelta

from httpx import AsyncClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.infrastructure.database.models import (
    EmergencyDispatch,
    EmergencyStatus,
    NotificationChannel,
    NotificationStatus,
)
from app.infrastructure.sms.base import StubSMSProvider
from app.modules.emergency.service import escalate_unacknowledged_emergency
from app.modules.notifications.service import dispatch_notification
from tests.test_identity_and_users import register_account


async def _setup_elder_and_caretaker(
    client: AsyncClient,
    *,
    elder_phone: str,
    care_email: str,
) -> tuple[str, dict[str, str], str, dict[str, str]]:
    elder = await register_account(client, phone_e164=elder_phone, device_id=f"ed-{elder_phone}")
    caretaker = await register_account(
        client,
        account_type="caretaker",
        phone_e164=None,
        email=care_email,
        display_name="Care Taker",
        device_id=f"cd-{care_email}",
    )
    elder_id = elder["user"]["id"]
    care_id = caretaker["user"]["id"]
    elder_headers = {"Authorization": f"Bearer {elder['access_token']}"}
    care_headers = {"Authorization": f"Bearer {caretaker['access_token']}"}

    inv = await client.post(
        f"/api/v1/elders/{elder_id}/care-network/invitations",
        headers=elder_headers,
        json={
            "invited_contact": care_email,
            "relationship": "daughter",
            "role": "primary_caretaker",
            "permissions": {
                "can_view_wellness": True,
                "can_manage_health": True,
                "can_manage_schedules": True,
                "can_manage_contacts": True,
                "can_receive_emergency": True,
            },
        },
    )
    await client.post(
        f"/api/v1/care-network/invitations/{inv.json()['id']}/accept",
        headers=care_headers,
    )
    return elder_id, elder_headers, care_id, care_headers


async def test_wellness_insights_idempotency_and_routines(client: AsyncClient) -> None:
    elder_id, elder_headers, _, care_headers = await _setup_elder_and_caretaker(
        client, elder_phone="+919870000001", care_email="care1@example.com"
    )

    today = datetime.now(UTC).date()
    for offset in range(3):
        d = (today - timedelta(days=offset)).isoformat()
        r = await client.post(
            f"/api/v1/elders/{elder_id}/wellness/checkins",
            headers={**elder_headers, "Idempotency-Key": f"chk-{offset}"},
            json={"checkin_date": d, "mood": 2, "energy": 3},
        )
        assert r.status_code == 201

    # Idempotency conflict on same key with different payload
    conflict = await client.post(
        f"/api/v1/elders/{elder_id}/wellness/checkins",
        headers={**elder_headers, "Idempotency-Key": "chk-0"},
        json={"checkin_date": today.isoformat(), "mood": 5, "energy": 5},
    )
    assert conflict.status_code == 409
    assert conflict.json()["error"]["code"] == "IDEMPOTENCY_CONFLICT"

    # Elder sees LOW_MOOD_STREAK insight; caretaker denied without consent
    insights_elder = await client.get(
        f"/api/v1/elders/{elder_id}/wellness/insights", headers=elder_headers
    )
    assert insights_elder.status_code == 200
    assert any(i["code"] == "LOW_MOOD_STREAK" for i in insights_elder.json()["items"])

    denied = await client.get(
        f"/api/v1/elders/{elder_id}/wellness/summary", headers=care_headers
    )
    assert denied.status_code == 403

    await client.put(
        f"/api/v1/elders/{elder_id}/consents/family_wellness_sharing",
        headers=elder_headers,
        json={"granted": True, "version": "1.0"},
    )
    summary = await client.get(
        f"/api/v1/elders/{elder_id}/wellness/summary", headers=care_headers
    )
    assert summary.status_code == 200
    assert summary.json()["trend_direction"] == "needs_attention"

    # Routines create & idempotent completion
    routine = await client.post(
        f"/api/v1/elders/{elder_id}/routines",
        headers=elder_headers,
        json={"title": "Morning Walk", "category": "walking"},
    )
    assert routine.status_code == 201
    rid = routine.json()["id"]

    mut_id = str(uuid.uuid4())
    c1 = await client.post(
        f"/api/v1/elders/{elder_id}/routines/{rid}/complete",
        headers=elder_headers,
        json={
            "completion_date": today.isoformat(),
            "status": "completed",
            "client_mutation_id": mut_id,
        },
    )
    c2 = await client.post(
        f"/api/v1/elders/{elder_id}/routines/{rid}/complete",
        headers=elder_headers,
        json={
            "completion_date": today.isoformat(),
            "status": "completed",
            "client_mutation_id": mut_id,
        },
    )
    assert c1.status_code == 201
    assert c1.json()["id"] == c2.json()["id"]


async def test_health_management_and_recurring_reminders(client: AsyncClient) -> None:
    elder_id, elder_headers, _, care_headers = await _setup_elder_and_caretaker(
        client, elder_phone="+919870000002", care_email="care2@example.com"
    )

    # Caretaker blocked without health_data_sharing consent
    blocked = await client.get(
        f"/api/v1/elders/{elder_id}/health/profile", headers=care_headers
    )
    assert blocked.status_code == 403

    await client.put(
        f"/api/v1/elders/{elder_id}/consents/health_data_sharing",
        headers=elder_headers,
        json={"granted": True, "version": "1.0"},
    )
    prof = await client.patch(
        f"/api/v1/elders/{elder_id}/health/profile",
        headers=care_headers,
        json={"allergies": ["Penicillin"], "medical_conditions": ["Hypertension"]},
    )
    assert prof.status_code == 200
    assert prof.json()["allergies"] == ["Penicillin"]

    sched_dt = datetime(2026, 12, 1, 9, 0, tzinfo=UTC)
    daily_rem = await client.post(
        f"/api/v1/elders/{elder_id}/health/reminders",
        headers=elder_headers,
        json={
            "reminder_type": "medication",
            "title": "BP Tablet",
            "scheduled_at": sched_dt.isoformat(),
            "frequency": "daily",
        },
    )
    assert daily_rem.status_code == 201
    rem_id = daily_rem.json()["id"]

    done = await client.post(
        f"/api/v1/elders/{elder_id}/health/reminders/{rem_id}/complete",
        headers=elder_headers,
    )
    assert done.status_code == 200
    assert done.json()["status"] == "active"
    assert done.json()["scheduled_at"].startswith("2026-12-02T09:00:00")


async def test_family_engagement_notifications_and_emergency_escalation(
    client: AsyncClient,
    db_sessionmaker: async_sessionmaker[AsyncSession],
) -> None:
    elder_id, elder_headers, care_id, care_headers = await _setup_elder_and_caretaker(
        client, elder_phone="+919870000003", care_email="care3@example.com"
    )

    # Family engagement lifecycle
    eng = await client.post(
        f"/api/v1/elders/{elder_id}/family/engagement/schedule",
        headers=elder_headers,
        json={
            "caretaker_user_id": care_id,
            "engagement_type": "call",
            "title": "Sunday catch-up",
            "scheduled_at": datetime(2026, 12, 6, 11, 0, tzinfo=UTC).isoformat(),
        },
    )
    assert eng.status_code == 201
    eng_done = await client.post(
        f"/api/v1/elders/{elder_id}/family/engagement/{eng.json()['id']}/complete",
        headers=care_headers,
    )
    assert eng_done.status_code == 200
    assert eng_done.json()["status"] == "completed"

    # Notification quiet hours & daily cap vs emergency bypass
    await client.patch(
        "/api/v1/notifications/preferences",
        headers=care_headers,
        json={"max_daily_non_emergency": 1, "quiet_hours_start": "22:00:00", "quiet_hours_end": "07:00:00"},
    )
    async with db_sessionmaker() as db:
        sms = StubSMSProvider()
        # 23:00 IST (17:30 UTC) -> inside quiet hours -> SUPPRESSED
        n_quiet = await dispatch_notification(
            db,
            user_id=uuid.UUID(elder_id),
            elder_user_id=uuid.UUID(elder_id),
            notification_type="family_call_reminder",
            channel=NotificationChannel.SMS,
            title="Call Reminder",
            body="Time to call family",
            now_utc=datetime(2026, 11, 28, 17, 30, tzinfo=UTC),
            sms_provider=sms,
        )
        assert n_quiet.delivery_status == NotificationStatus.SUPPRESSED

        # Emergency bypasses quiet hours
        n_emg = await dispatch_notification(
            db,
            user_id=uuid.UUID(elder_id),
            elder_user_id=uuid.UUID(elder_id),
            notification_type="emergency_alert",
            channel=NotificationChannel.SMS,
            title="SOS",
            body="Urgent help",
            is_emergency=True,
            now_utc=datetime(2026, 11, 28, 17, 30, tzinfo=UTC),
            sms_provider=sms,
        )
        assert n_emg.delivery_status == NotificationStatus.SENT
        await db.commit()

    # Add Tier 1 primary contact and Tier 2 secondary contact
    await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=elder_headers,
        json={
            "name": "Primary Daughter",
            "relationship": "daughter",
            "phone_e164": "+919811111111",
            "priority": 1,
            "is_primary": True,
        },
    )
    await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=elder_headers,
        json={
            "name": "Secondary Neighbor",
            "relationship": "neighbor",
            "phone_e164": "+919822222222",
            "priority": 2,
            "is_primary": False,
        },
    )

    # Trigger emergency without location consent -> location stripped
    trig = await client.post(
        f"/api/v1/elders/{elder_id}/emergency/trigger",
        headers={**elder_headers, "Idempotency-Key": "sos-1"},
        json={
            "trigger_type": "sos_button",
            "location": {"lat": 28.6139, "lng": 77.2090},
        },
    )
    assert trig.status_code == 201
    event_id = uuid.UUID(trig.json()["id"])
    assert trig.json()["location"] is None
    assert trig.json()["status"] == "notifying_primary"
    assert len(trig.json()["dispatches"]) == 1
    assert trig.json()["dispatches"][0]["escalation_tier"] == 1

    # Unacknowledged escalation -> Tier 2 notified
    async with db_sessionmaker() as db:
        escalated_status = await escalate_unacknowledged_emergency(db, event_id)
        assert escalated_status == EmergencyStatus.ESCALATED_SECONDARY
        dispatches = (
            await db.execute(
                select(EmergencyDispatch).where(
                    EmergencyDispatch.emergency_event_id == event_id
                )
            )
        ).scalars().all()
        assert {d.escalation_tier for d in dispatches} == {1, 2}

    # Caretaker acknowledges and resolves
    ack = await client.post(
        f"/api/v1/elders/{elder_id}/emergency/events/{event_id}/acknowledge",
        headers=care_headers,
    )
    assert ack.status_code == 200
    assert ack.json()["status"] == "acknowledged"

    res = await client.post(
        f"/api/v1/elders/{elder_id}/emergency/events/{event_id}/resolve",
        headers=care_headers,
        json={"false_alarm": False, "resolution_note": "Reached parent safely"},
    )
    assert res.status_code == 200
    assert res.json()["status"] == "resolved"

    # Subscription verification upgrades entitlements
    sub = await client.post(
        "/api/v1/subscriptions/verify",
        headers=elder_headers,
        json={"provider": "internal_pilot", "receipt_token": "PLUS-2026-BETA"},
    )
    assert sub.status_code == 200
    assert sub.json()["plan"] == "family_plus"
