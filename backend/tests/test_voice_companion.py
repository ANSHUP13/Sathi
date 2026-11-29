import uuid
from collections.abc import AsyncGenerator
from datetime import UTC, datetime, time, timedelta

from fastapi.testclient import TestClient
from httpx import AsyncClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.infrastructure.database.models import (
    CallSchedule,
    CallStatus,
    Conversation,
    OutboxEvent,
    UserMemory,
    VoiceCall,
    VoiceCallEvent,
)
from app.infrastructure.database.session import get_db
from app.infrastructure.telephony.base import StubTelephonyProvider
from app.modules.voice_companion.scheduling import compute_retry_time, is_in_quiet_hours
from app.voice_gateway import app as voice_app
from app.workers.scheduler import poll_due_call_schedules
from app.workers.worker import execute_call_initiation
from tests.test_identity_and_users import register_account


def test_quiet_hours_and_retry_deferral() -> None:
    # Overnight window 21:00 to 08:00 IST
    assert is_in_quiet_hours(time(22, 30), time(21, 0), time(8, 0)) is True
    assert is_in_quiet_hours(time(7, 59), time(21, 0), time(8, 0)) is True
    assert is_in_quiet_hours(time(10, 0), time(21, 0), time(8, 0)) is False

    # 21:15 IST + 30 min = 21:45 IST (inside quiet hours) -> deferred to 10:00 IST next day
    now_utc = datetime(2026, 11, 28, 15, 45, tzinfo=UTC)  # 21:15 IST
    retry_at = compute_retry_time(
        retry_count=0,
        retry_policy={"max_retries": 2, "backoff_minutes": [30, 90], "respect_quiet_hours": True},
        timezone_name="Asia/Kolkata",
        quiet_start=time(21, 0),
        quiet_end=time(8, 0),
        preferred_time_local=time(10, 0),
        now_utc=now_utc,
    )
    assert retry_at is not None
    assert retry_at == datetime(2026, 11, 29, 4, 30, tzinfo=UTC)  # 10:00 IST next day

    # Exhausted retries returns None
    assert (
        compute_retry_time(
            retry_count=2,
            retry_policy={"max_retries": 2, "backoff_minutes": [30, 90]},
            timezone_name="Asia/Kolkata",
            quiet_start=time(21, 0),
            quiet_end=time(8, 0),
            preferred_time_local=time(10, 0),
            now_utc=now_utc,
        )
        is None
    )


async def test_trigger_call_consent_and_idempotency(client: AsyncClient) -> None:
    elder = await register_account(client, phone_e164="+919844444444", device_id="el-1")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}

    # Blocked without ai_voice_calls consent
    blocked = await client.post(
        f"/api/v1/elders/{elder_id}/voice/calls/trigger",
        headers=headers,
    )
    assert blocked.status_code == 403
    assert blocked.json()["error"]["code"] == "CONSENT_REQUIRED"

    # Grant consent and trigger with Idempotency-Key
    consent = await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True, "version": "1.0"},
    )
    assert consent.status_code == 200

    idem_headers = {**headers, "Idempotency-Key": "trigger-001"}
    first = await client.post(
        f"/api/v1/elders/{elder_id}/voice/calls/trigger", headers=idem_headers
    )
    second = await client.post(
        f"/api/v1/elders/{elder_id}/voice/calls/trigger", headers=idem_headers
    )
    assert first.status_code == 202
    assert second.status_code == 202
    assert first.json()["id"] == second.json()["id"]


async def test_schedule_poll_call_lifecycle_and_privacy(
    client: AsyncClient,
    db_sessionmaker: async_sessionmaker[AsyncSession],
) -> None:
    elder = await register_account(client, phone_e164="+919855555555", device_id="el-2")
    caretaker = await register_account(
        client,
        account_type="caretaker",
        phone_e164=None,
        email="son@example.com",
        display_name="Amit",
        device_id="care-2",
    )
    elder_id = elder["user"]["id"]
    elder_headers = {"Authorization": f"Bearer {elder['access_token']}"}
    care_headers = {"Authorization": f"Bearer {caretaker['access_token']}"}

    # Link caretaker with can_view_wellness
    inv = await client.post(
        f"/api/v1/elders/{elder_id}/care-network/invitations",
        headers=elder_headers,
        json={
            "invited_contact": "son@example.com",
            "relationship": "son",
            "role": "primary_caretaker",
            "permissions": {
                "can_view_wellness": True,
                "can_manage_health": False,
                "can_manage_schedules": True,
                "can_manage_contacts": False,
                "can_receive_emergency": True,
            },
        },
    )
    await client.post(
        f"/api/v1/care-network/invitations/{inv.json()['id']}/accept",
        headers=care_headers,
    )

    # Elder grants ai_voice_calls, keeps transcript_retention=False
    await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=elder_headers,
        json={"granted": True, "version": "1.0"},
    )

    # Create schedule and fast-forward next_run_at so scheduler picks it up
    sched_resp = await client.post(
        f"/api/v1/elders/{elder_id}/voice/schedules",
        headers=elder_headers,
        json={"frequency_type": "daily", "preferred_time_local": "10:00:00"},
    )
    assert sched_resp.status_code == 201
    sched_id = uuid.UUID(sched_resp.json()["id"])

    async with db_sessionmaker() as db:
        sched = await db.get(CallSchedule, sched_id)
        assert sched is not None
        sched.next_run_at = datetime.now(UTC) - timedelta(minutes=1)
        await db.commit()

    # Polling twice creates only 1 VoiceCall due to idempotency_key
    assert await poll_due_call_schedules(db_sessionmaker) == 1
    assert await poll_due_call_schedules(db_sessionmaker) == 0

    async with db_sessionmaker() as db:
        call = (
            await db.execute(select(VoiceCall).where(VoiceCall.schedule_id == sched_id))
        ).scalar_one()
        telephony = StubTelephonyProvider()
        new_status = await execute_call_initiation(db, call.id, telephony=telephony)
        assert new_status == CallStatus.RINGING
        assert len(telephony.initiated_calls) == 1
        await db.refresh(call)
        assert call.provider_call_id is not None
        provider_call_id = call.provider_call_id

    # Webhook drives call -> answered -> completed -> processed
    for event_type in ("answered", "in_conversation"):
        r = await client.post(
            "/api/v1/webhooks/telephony/stub_telephony",
            json={"provider_call_id": provider_call_id, "event_type": event_type},
        )
        assert r.status_code == 200

    completed = await client.post(
        "/api/v1/webhooks/telephony/stub_telephony",
        json={
            "provider_call_id": provider_call_id,
            "event_type": "completed",
            "duration_seconds": 180,
            "transcript_text": "I spent time in my garden today and felt a bit lonely.",
        },
    )
    assert completed.status_code == 200
    assert completed.json()["status"] == "processed"

    # Verify transcript was NOT retained because transcript_retention is false,
    # while summary and extracted memory WERE stored.
    async with db_sessionmaker() as db:
        conv = (await db.execute(select(Conversation))).scalar_one()
        assert conv.transcript_encrypted is None
        assert conv.structured_outcome_json["loneliness_signal"] is True
        mems = (await db.execute(select(UserMemory))).scalars().all()
        assert len(mems) == 1
        assert "garden" in mems[0].memory_content.lower()
        events = (
            await db.execute(
                select(VoiceCallEvent).where(VoiceCallEvent.voice_call_id == uuid.UUID(completed.json()["id"]))
            )
        ).scalars().all()
        assert len(events) >= 5

    # Caretaker cannot view conversations until family_wellness_sharing is granted
    c_denied = await client.get(f"/api/v1/elders/{elder_id}/conversations", headers=care_headers)
    assert c_denied.status_code == 403

    await client.put(
        f"/api/v1/elders/{elder_id}/consents/family_wellness_sharing",
        headers=elder_headers,
        json={"granted": True, "version": "1.0"},
    )
    c_allowed = await client.get(f"/api/v1/elders/{elder_id}/conversations", headers=care_headers)
    assert c_allowed.status_code == 200
    assert len(c_allowed.json()["items"]) == 1

    # Caretaker is always denied raw AI memories; elder can read and delete
    mem_denied = await client.get(f"/api/v1/elders/{elder_id}/memories", headers=care_headers)
    assert mem_denied.status_code == 403
    mem_elder = await client.get(f"/api/v1/elders/{elder_id}/memories", headers=elder_headers)
    assert mem_elder.status_code == 200
    assert len(mem_elder.json()["items"]) == 1


async def test_voice_gateway_websocket_turn_and_urgent_escalation(
    client: AsyncClient,
    db_sessionmaker: async_sessionmaker[AsyncSession],
) -> None:
    elder = await register_account(client, phone_e164="+919866666666", device_id="el-3")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}
    await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True, "version": "1.0"},
    )
    trigger = await client.post(
        f"/api/v1/elders/{elder_id}/voice/calls/trigger", headers=headers
    )
    call_id = uuid.UUID(trigger.json()["id"])

    # Move call to ANSWERED before stream connects
    async with db_sessionmaker() as db:
        call = await db.get(VoiceCall, call_id)
        assert call is not None
        call.status = CallStatus.ANSWERED
        await db.commit()

    async def override_voice_db() -> AsyncGenerator[AsyncSession, None]:
        async with db_sessionmaker() as session:
            yield session

    voice_app.dependency_overrides[get_db] = override_voice_db
    try:
        with (
            TestClient(voice_app) as ws_client,
            ws_client.websocket_connect(f"/internal/voice/stream/{call_id}") as ws,
        ):
            ws.send_bytes(b"Hello Saathi, I am doing well today")
            reply1 = ws.receive_bytes()
            assert b"glad we are talking" in reply1

            ws.send_bytes(b"Please help me, this is an urgent emergency")
            reply2 = ws.receive_bytes()
            assert b"alerting your family contact" in reply2
    finally:
        voice_app.dependency_overrides.clear()

    async with db_sessionmaker() as db:
        call = await db.get(VoiceCall, call_id)
        assert call is not None
        assert call.status == CallStatus.ESCALATION_REQUIRED
        urgent = (
            await db.execute(
                select(OutboxEvent).where(OutboxEvent.event_type == "UrgentHelpFlagged")
            )
        ).scalars().all()
        assert len(urgent) == 1


async def test_proactive_checkin_checks_and_completes_routines_and_reminders(
    client: AsyncClient,
    db_sessionmaker: async_sessionmaker[AsyncSession],
    monkeypatch,
) -> None:
    from datetime import UTC, datetime, timedelta

    from app.infrastructure.ai.companion import CompanionTurnDecision, SaathiCompanionAgent
    from app.infrastructure.database.models import RoutineCompletion

    elder = await register_account(client, phone_e164="+919877777777", device_id="el-chk-1")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}
    await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True, "version": "1.0"},
    )

    routine_resp = await client.post(
        f"/api/v1/elders/{elder_id}/routines",
        headers=headers,
        json={"title": "Morning 20 min walk", "category": "walking"},
    )
    assert routine_resp.status_code == 201
    routine_id = routine_resp.json()["id"]

    rem_resp = await client.post(
        f"/api/v1/elders/{elder_id}/health/reminders",
        headers=headers,
        json={
            "reminder_type": "medication",
            "title": "BP Tablet",
            "scheduled_at": (datetime.now(UTC) + timedelta(hours=1)).isoformat(),
            "frequency": "once",
            "source": "user",
        },
    )
    assert rem_resp.status_code == 201
    reminder_id = rem_resp.json()["id"]

    start_resp = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions",
        headers=headers,
        json={"language": "hi-IN", "session_mode": "proactive_checkin"},
    )
    assert start_resp.status_code == 201
    greeting = start_resp.json()["greeting_text"]
    assert "Morning 20 min walk" in greeting
    assert "BP Tablet" in greeting
    session_id = start_resp.json()["session_id"]

    captured_context: dict = {}

    async def fake_respond(self, *, system_prompt, history, user_utterance, language, elder_context):
        captured_context.update(elder_context)
        return CompanionTurnDecision(
            reply_text="Bahut badhiya! Maine aapka Morning 20 min walk aur BP Tablet done mark kar diya hai.",
            intent="reminder_query",
            detected_language="hi-IN",
            completed_reminder_ids=[reminder_id],
            completed_routine_ids=[routine_id],
        )

    monkeypatch.setattr(SaathiCompanionAgent, "respond", fake_respond)

    turn_resp = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "Haan maine morning walk kar li aur BP tablet bhi le li", "language": "hi-IN"},
    )
    assert turn_resp.status_code == 200
    body = turn_resp.json()
    assert body["completed_reminder_ids"] == [reminder_id]
    assert body["completed_routine_ids"] == [routine_id]
    assert captured_context.get("session_mode") == "proactive_checkin"
    assert any(rt["id"] == routine_id for rt in captured_context.get("pending_routines", []))

    async with db_sessionmaker() as db:
        completions = (
            await db.execute(
                select(RoutineCompletion).where(
                    RoutineCompletion.routine_id == uuid.UUID(routine_id)
                )
            )
        ).scalars().all()
        assert len(completions) == 1
        assert completions[0].status.value == "completed"

    rem_list = await client.get(f"/api/v1/elders/{elder_id}/health/reminders", headers=headers)
    assert rem_list.status_code == 200
    matched = [r for r in rem_list.json()["items"] if r["id"] == reminder_id]
    assert matched[0]["status"] == "completed"
