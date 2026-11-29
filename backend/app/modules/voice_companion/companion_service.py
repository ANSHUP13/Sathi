import logging
import uuid
from datetime import UTC, date, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from fastapi import status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import get_settings
from app.core.exceptions import AppError
from app.core.permissions import ElderAccessContext, require_consent
from app.infrastructure.ai.companion import SaathiCompanionAgent
from app.infrastructure.database.models import (
    CallOutcome,
    CallStatus,
    CallType,
    CareContact,
    ConsentType,
    EmergencyTriggerType,
    HealthProfile,
    HealthReminder,
    MemoryType,
    Notification,
    NotificationChannel,
    ReminderSource,
    ReminderStatus,
    ReminderType,
    Routine,
    RoutineCompletion,
    RoutineCompletionStatus,
    User,
    UserMemory,
    UserProfile,
    VoiceCall,
    VoiceCallEvent,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.sms.base import get_sms_provider
from app.modules.conversation.context import build_call_context_bundle
from app.modules.conversation.processor import process_completed_conversation
from app.modules.emergency import service as emergency_service
from app.modules.voice_companion.schemas import (
    CompanionSessionStartRequest,
    CompanionSessionStartResponse,
    CompanionTurnRequest,
    CompanionTurnResponse,
    EmergencyTransferDetails,
    VoiceCallResponse,
)
from app.modules.voice_companion.state_machine import VoiceCallStateMachine

logger = logging.getLogger(__name__)


async def _load_representative(
    db: AsyncSession, elder_id: uuid.UUID
) -> tuple[str, str | None, str | None]:
    stmt = (
        select(CareContact)
        .where(CareContact.elder_user_id == elder_id)
        .order_by(
            CareContact.is_emergency_contact.desc(),
            CareContact.is_primary.desc(),
            CareContact.priority.asc(),
        )
        .limit(1)
    )
    contact = (await db.execute(stmt)).scalar_one_or_none()
    if contact is not None:
        return contact.name, contact.relationship, contact.phone_e164
    settings = get_settings()
    return (
        settings.human_representative_name,
        "Human Representative",
        settings.human_representative_phone_e164,
    )


def _resolve_elder_today(tz_name: str | None) -> date:
    try:
        tz = ZoneInfo(tz_name or "Asia/Kolkata")
    except Exception:  # noqa: BLE001
        tz = ZoneInfo("Asia/Kolkata")
    return datetime.now(tz).date()


async def _load_pending_routines_and_reminders(
    db: AsyncSession,
    elder_id: uuid.UUID,
    tz_name: str | None,
) -> tuple[list[Routine], list[HealthReminder], date]:
    today_local = _resolve_elder_today(tz_name)
    active_routines = list(
        (
            await db.execute(
                select(Routine)
                .where(Routine.elder_user_id == elder_id, Routine.is_active.is_(True))
                .order_by(Routine.created_at.asc())
            )
        )
        .scalars()
        .all()
    )
    completed_today_ids = set(
        (
            await db.execute(
                select(RoutineCompletion.routine_id).where(
                    RoutineCompletion.elder_user_id == elder_id,
                    RoutineCompletion.completion_date == today_local,
                    RoutineCompletion.status == RoutineCompletionStatus.COMPLETED,
                )
            )
        )
        .scalars()
        .all()
    )
    pending_routines = [rt for rt in active_routines if rt.id not in completed_today_ids]

    reminder_rows = list(
        (
            await db.execute(
                select(HealthReminder)
                .where(
                    HealthReminder.elder_user_id == elder_id,
                    HealthReminder.status == ReminderStatus.ACTIVE,
                )
                .order_by(HealthReminder.scheduled_at.asc())
                .limit(5)
            )
        )
        .scalars()
        .all()
    )
    return pending_routines, reminder_rows, today_local


async def _load_turn_events(db: AsyncSession, call_id: uuid.UUID) -> list[VoiceCallEvent]:
    stmt = (
        select(VoiceCallEvent)
        .where(
            VoiceCallEvent.voice_call_id == call_id,
            VoiceCallEvent.event_source == "ai_companion_turn",
        )
        .order_by(VoiceCallEvent.created_at.asc(), VoiceCallEvent.id.asc())
    )
    return list((await db.execute(stmt)).scalars().all())


def _format_transcript(turn_events: list[VoiceCallEvent]) -> str:
    lines: list[str] = []
    for ev in turn_events:
        role = ev.payload_json.get("role", "user")
        text = str(ev.payload_json.get("text", "")).strip()
        if text:
            speaker = "Saathi" if role == "assistant" else "Elder"
            lines.append(f"{speaker}: {text}")
    return "\n".join(lines)


async def start_companion_session(
    db: AsyncSession,
    access: ElderAccessContext,
    payload: CompanionSessionStartRequest | None = None,
) -> CompanionSessionStartResponse:
    await require_consent(db, access.elder_id, ConsentType.AI_VOICE_CALLS)
    profile = await db.get(UserProfile, access.elder_id)
    language = (
        payload.language
        if payload and payload.language
        else (profile.preferred_language if profile else "hi-IN")
    )
    display_name = (profile.preferred_name or profile.display_name) if profile else "Friend"
    now = datetime.now(UTC)

    call = VoiceCall(
        elder_user_id=access.elder_id,
        scheduled_at=now,
        initiated_at=now,
        answered_at=now,
        call_type=CallType.USER_REQUESTED,
        language=language,
        provider="in_app_ai_companion",
        provider_call_id=f"companion_{uuid.uuid4()}",
        idempotency_key=f"ai_companion:{access.elder_id}:{uuid.uuid4()}",
        status=CallStatus.IN_CONVERSATION,
    )
    db.add(call)
    await db.flush()

    session_mode = payload.session_mode if payload else "manual"
    reminder_title = (payload.reminder_title or "").strip() if payload else ""
    if session_mode == "reminder_call" and reminder_title:
        if language.lower().startswith("hi"):
            greeting = (
                f"Namaste {display_name}! Main Saathi bol raha hoon. "
                f"Aapke liye ek zaroori reminder hai: {reminder_title}. "
                "Kya aapne yeh kar liya, aur aapki tabiyat kaisi hai abhi?"
            )
        else:
            greeting = (
                f"Namaste {display_name}! This is Saathi calling with your reminder: "
                f"{reminder_title}. Have you taken care of this, and how are you feeling right now?"
            )
    elif session_mode == "proactive_checkin":
        pending_routines, active_reminders, _ = await _load_pending_routines_and_reminders(
            db, access.elder_id, profile.timezone if profile else None
        )
        routine_names = [rt.title for rt in pending_routines[:3]]
        reminder_names = [rm.title for rm in active_reminders[:3]]
        if language.lower().startswith("hi"):
            parts = [
                f"Namaste {display_name}! Main Saathi bol raha hoon, aapka haal-chaal poochhne ke liye call kiya hai.",
                "Aapki tabiyat kaisi hai abhi?",
            ]
            if routine_names:
                parts.append(
                    f"Aaj aapka daily routine ({', '.join(routine_names)}) complete ho gaya kya?"
                )
            if reminder_names:
                parts.append(
                    f"Saath hi aapke pending reminders ({', '.join(reminder_names)}) mein se aapne kaunse poore kar liye hain?"
                )
            if not routine_names and not reminder_names:
                parts.append("Aapne apni dawa li ki nahi, aur khana khaya ki nahi?")
            greeting = " ".join(parts)
        else:
            parts = [
                f"Namaste {display_name}! This is Saathi calling to check on you.",
                "How are you feeling right now?",
            ]
            if routine_names:
                parts.append(
                    f"Have you completed your daily routine today ({', '.join(routine_names)})?"
                )
            if reminder_names:
                parts.append(
                    f"Also, for your pending reminders ({', '.join(reminder_names)}), have you taken care of them?"
                )
            if not routine_names and not reminder_names:
                parts.append("Have you taken your medicine and had something to eat?")
            greeting = " ".join(parts)
    elif language.lower().startswith("hi"):
        greeting = (
            f"Namaste {display_name}! Main Saathi hoon. Aap kaise hain? "
            "Aaj aap mujhse kya baat karna chahte hain?"
        )
    else:
        greeting = (
            f"Namaste {display_name}! I am Saathi. How are you feeling right now? "
            "Tell me how I can help you today."
        )

    db.add(
        VoiceCallEvent(
            voice_call_id=call.id,
            from_status=None,
            to_status=CallStatus.IN_CONVERSATION,
            event_source="ai_companion_session",
            payload_json={
                "actor_user_id": str(access.actor.user_id),
                "language": language,
                "session_mode": session_mode,
            },
        )
    )
    db.add(
        VoiceCallEvent(
            voice_call_id=call.id,
            from_status=CallStatus.IN_CONVERSATION,
            to_status=CallStatus.IN_CONVERSATION,
            event_source="ai_companion_turn",
            payload_json={"role": "assistant", "text": greeting, "intent": "greeting"},
        )
    )
    await db.commit()

    rep_name, _, rep_phone = await _load_representative(db, access.elder_id)
    return CompanionSessionStartResponse(
        session_id=call.id,
        elder_user_id=access.elder_id,
        language=language,
        status=call.status.value,
        greeting_text=greeting,
        representative_name=rep_name,
        representative_phone_e164=rep_phone,
    )


async def submit_companion_turn(
    db: AsyncSession,
    access: ElderAccessContext,
    session_id: uuid.UUID,
    payload: CompanionTurnRequest,
) -> CompanionTurnResponse:
    await require_consent(db, access.elder_id, ConsentType.AI_VOICE_CALLS)
    call = await db.get(VoiceCall, session_id)
    if call is None or call.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Voice session not found.")

    bundle = await build_call_context_bundle(db, access.elder_id)
    language = payload.language or call.language or bundle.language

    elder_user = await db.get(User, access.elder_id)
    profile = await db.get(UserProfile, access.elder_id)
    health_profile = (
        await db.execute(
            select(HealthProfile).where(HealthProfile.elder_user_id == access.elder_id)
        )
    ).scalar_one_or_none()
    pending_routines, reminder_rows, today_local = await _load_pending_routines_and_reminders(
        db, access.elder_id, profile.timezone if profile else None
    )
    session_ev = (
        await db.execute(
            select(VoiceCallEvent)
            .where(
                VoiceCallEvent.voice_call_id == call.id,
                VoiceCallEvent.event_source == "ai_companion_session",
            )
            .limit(1)
        )
    ).scalar_one_or_none()
    session_mode = (
        str(session_ev.payload_json.get("session_mode") or "manual")
        if session_ev and session_ev.payload_json
        else "manual"
    )

    rep_name, rep_relationship, rep_phone = await _load_representative(db, access.elder_id)
    preferred_hospital = (
        str(health_profile.preferred_hospital_json.get("name"))
        if health_profile and health_profile.preferred_hospital_json.get("name")
        else None
    )
    prefs = dict(profile.preferences_json or {}) if profile else {}
    elder_context: dict[str, Any] = {
        "display_name": bundle.display_name,
        "preferred_name": bundle.preferred_name,
        "language": language,
        "session_mode": session_mode,
        "age": prefs.get("age"),
        "education": prefs.get("education"),
        "living_situation": prefs.get("living_situation"),
        "interests": prefs.get("preferred_topics") or [],
        "representative_name": rep_name,
        "representative_phone_e164": rep_phone,
        "preferred_hospital": preferred_hospital,
        "medical_conditions": health_profile.medical_conditions_json if health_profile else [],
        "allergies": health_profile.allergies_json if health_profile else [],
        "health_notes": health_profile.notes if health_profile else None,
        "reminders": [f"{r.title} ({r.reminder_type.value})" for r in reminder_rows],
        "active_reminders": [
            {"id": str(r.id), "title": r.title, "reminder_type": r.reminder_type.value}
            for r in reminder_rows
        ],
        "pending_routines": [
            {"id": str(rt.id), "title": rt.title, "category": rt.category.value}
            for rt in pending_routines
        ],
        "memories": bundle.memories,
    }

    prior_turns = await _load_turn_events(db, call.id)
    history = [
        {"role": str(ev.payload_json.get("role", "user")), "content": str(ev.payload_json.get("text", ""))}
        for ev in prior_turns
        if ev.payload_json.get("text")
    ]

    agent = SaathiCompanionAgent()
    decision = await agent.respond(
        system_prompt=bundle.system_prompt,
        history=history,
        user_utterance=payload.user_text,
        language=language,
        elder_context=elder_context,
    )

    state_for_turn = call.status
    user_ev = VoiceCallEvent(
        voice_call_id=call.id,
        from_status=state_for_turn,
        to_status=state_for_turn,
        event_source="ai_companion_turn",
        payload_json={"role": "user", "text": payload.user_text},
    )
    bot_ev = VoiceCallEvent(
        voice_call_id=call.id,
        from_status=state_for_turn,
        to_status=state_for_turn,
        event_source="ai_companion_turn",
        payload_json={
            "role": "assistant",
            "text": decision.reply_text,
            "intent": decision.intent,
            "detected_language": decision.detected_language,
            "severity": decision.severity,
            "is_emergency": decision.is_emergency,
        },
    )
    db.add(user_ev)
    db.add(bot_ev)

    transfer_details: EmergencyTransferDetails | None = None

    if decision.is_emergency:
        now = datetime.now(UTC)
        if call.status == CallStatus.IN_CONVERSATION:
            VoiceCallStateMachine.transition(
                db,
                call,
                CallStatus.ESCALATION_REQUIRED,
                event_source="ai_companion_emergency",
                payload={
                    "urgency_level": decision.urgency_level,
                    "symptoms": decision.detected_symptoms,
                    "utterance_excerpt": payload.user_text[:160],
                },
            )
            call.completed_at = now
            call.outcome = CallOutcome.ESCALATION_TRIGGERED
            OutboxRepository(db).add_event(
                aggregate_type="voice_call",
                aggregate_id=call.id,
                event_type="UrgentHelpFlagged",
                payload={
                    "voice_call_id": str(call.id),
                    "elder_user_id": str(access.elder_id),
                    "symptoms": decision.detected_symptoms,
                    "urgency_level": decision.urgency_level,
                    "utterance_excerpt": payload.user_text[:160],
                },
            )

        city_val = str(profile.address_json.get("city")) if profile and profile.address_json.get("city") else None
        conditions = list(health_profile.medical_conditions_json) if health_profile else []
        allergies = list(health_profile.allergies_json) if health_profile else []
        health_notes = health_profile.notes if health_profile else None
        elder_name = profile.display_name if profile else bundle.display_name
        elder_phone = elder_user.phone_e164 if elder_user else None

        reason = decision.transfer_reason or "Emergency reported by elder during AI call."
        age_val = prefs.get("age")
        edu_val = prefs.get("education")
        elder_header = f"Elder: {elder_name}"
        if age_val:
            elder_header += f", Age {age_val}"
        if elder_phone:
            elder_header += f" ({elder_phone})"
        handoff_lines = [
            elder_header,
            f"Urgency: {decision.urgency_level.upper()}",
            f"Reason: {reason}",
            f"Elder said: \"{payload.user_text[:200]}\"",
        ]
        if edu_val:
            handoff_lines.append(f"Education: {edu_val}")
        if conditions:
            handoff_lines.append(f"Conditions: {', '.join(conditions)}")
        if allergies:
            handoff_lines.append(f"Allergies: {', '.join(allergies)}")
        if preferred_hospital:
            handoff_lines.append(f"Preferred Hospital: {preferred_hospital}")
        if city_val:
            handoff_lines.append(f"City: {city_val}")
        handoff_summary_text = "\n".join(handoff_lines)

        await db.flush()
        full_turns = [*prior_turns, user_ev, bot_ev]
        if call.status == CallStatus.ESCALATION_REQUIRED:
            await process_completed_conversation(
                db,
                call=call,
                transcript_text=_format_transcript(full_turns),
            )

        emergency_res = await emergency_service.trigger_emergency(
            db,
            access=access,
            trigger_type=EmergencyTriggerType.VOICE_REQUEST,
            location=payload.location,
            idempotency_key=f"voice_emg:{call.id}",
            context_summary=f"{elder_name}: {payload.user_text[:140]}",
        )
        transfer_details = EmergencyTransferDetails(
            emergency_event_id=uuid.UUID(str(emergency_res["id"])),
            emergency_status=str(emergency_res["status"]),
            urgency_level=decision.urgency_level,
            transfer_reason=reason,
            detected_symptoms=decision.detected_symptoms,
            latest_user_utterance=payload.user_text,
            representative_name=rep_name,
            representative_relationship=rep_relationship,
            representative_phone_e164=rep_phone,
            elder_name=elder_name,
            elder_phone_e164=elder_phone,
            preferred_language=language,
            city=city_val,
            medical_conditions=conditions,
            allergies=allergies,
            preferred_hospital=preferred_hospital,
            health_notes=health_notes,
            handoff_summary_text=handoff_summary_text,
            dispatched_contacts_count=len(emergency_res.get("dispatches", [])),
        )

        # ── Companion-context WhatsApp/SMS to primary caretaker ─────────────
        # Send the full handoff summary (why the emergency was triggered,
        # what the elder said, medical context) to the representative phone.
        # Failures are logged as WARNING and do NOT block the response.
        if rep_phone:
            try:
                sms_provider = get_sms_provider()
                sms_message = (
                    f"🚨 SAATHI EMERGENCY ALERT 🚨\n"
                    f"{handoff_summary_text}\n\n"
                    f"Saathi AI has detected an emergency during a voice call.\n"
                    f"Please respond immediately."
                )
                await sms_provider.send_sms(
                    to_phone_e164=rep_phone,
                    message=sms_message,
                )
                logger.info(
                    "Companion emergency WhatsApp/SMS sent to %s",
                    rep_phone,
                )
            except Exception as exc:  # noqa: BLE001
                logger.warning(
                    "Companion emergency WhatsApp/SMS failed for %s: %s",
                    rep_phone,
                    exc,
                )
        # ────────────────────────────────────────────────────────────────────

        action = "TRANSFER_TO_HUMAN"
    else:
        if decision.grievance_summary or decision.severity == "moderate_grievance":
            grievance_text = decision.grievance_summary or payload.user_text[:200]
            db.add(
                UserMemory(
                    elder_user_id=access.elder_id,
                    memory_type=MemoryType.CONCERN,
                    memory_content=f"Caretaker grievance note: {grievance_text}",
                    source="ai_companion_grievance",
                )
            )
            OutboxRepository(db).add_event(
                aggregate_type="voice_call",
                aggregate_id=call.id,
                event_type="ElderGrievanceNoted",
                payload={
                    "voice_call_id": str(call.id),
                    "elder_user_id": str(access.elder_id),
                    "severity": decision.severity,
                    "summary": grievance_text,
                },
            )
            linked_contacts = list(
                (
                    await db.execute(
                        select(CareContact).where(
                            CareContact.elder_user_id == access.elder_id,
                            CareContact.linked_user_id.is_not(None),
                        )
                    )
                )
                .scalars()
                .all()
            )
            for contact in linked_contacts:
                if contact.linked_user_id is not None:
                    db.add(
                        Notification(
                            user_id=contact.linked_user_id,
                            elder_user_id=access.elder_id,
                            notification_type="elder_grievance",
                            channel=NotificationChannel.IN_APP,
                            title=f"Care Note for {bundle.display_name}",
                            body=f"Saathi consoled {bundle.display_name} and noted: {grievance_text}",
                            payload_json={"voice_call_id": str(call.id), "severity": decision.severity},
                        )
                    )
        if decision.request_family_callback:
            OutboxRepository(db).add_event(
                aggregate_type="voice_call",
                aggregate_id=call.id,
                event_type="FamilyCallbackRequested",
                payload={
                    "voice_call_id": str(call.id),
                    "elder_user_id": str(access.elder_id),
                    "utterance_excerpt": payload.user_text[:160],
                },
            )
        if decision.reminder_request and decision.reminder_request.get("title"):
            req = decision.reminder_request
            raw_title = str(req["title"]).strip()[:160]
            raw_type = str(req.get("reminder_type") or "medication")
            try:
                rem_type = ReminderType(raw_type)
            except ValueError:
                rem_type = ReminderType.CUSTOM
            freq = str(req.get("frequency") or "daily")[:40]
            tz_name = (elder_user.timezone if elder_user and elder_user.timezone else "Asia/Kolkata")
            try:
                tz = ZoneInfo(tz_name)
            except Exception:  # noqa: BLE001
                tz = ZoneInfo("Asia/Kolkata")
            now_local = datetime.now(tz)
            hh, mm = 9, 0
            raw_time = str(req.get("time_hhmm") or "09:00")
            if ":" in raw_time:
                parts = raw_time.split(":", 1)
                if parts[0].isdigit() and parts[1][:2].isdigit():
                    hh = max(0, min(23, int(parts[0])))
                    mm = max(0, min(59, int(parts[1][:2])))
            target_local = datetime.combine(now_local.date(), time(hh, mm), tzinfo=tz)
            if target_local <= now_local:
                target_local = target_local + timedelta(days=1)
            db.add(
                HealthReminder(
                    elder_user_id=access.elder_id,
                    reminder_type=rem_type,
                    title=raw_title,
                    scheduled_at=target_local.astimezone(UTC),
                    frequency=freq,
                    source=ReminderSource.USER,
                )
            )
            logger.info("Voice-triggered reminder created for elder %s: %s", access.elder_id, raw_title)
        completed_reminder_ids: list[str] = []
        if decision.completed_reminder_ids:
            now_utc = datetime.now(UTC)
            reminders_by_id = {str(r.id): r for r in reminder_rows}
            for rid in decision.completed_reminder_ids:
                rem = reminders_by_id.get(rid)
                if rem is None:
                    continue
                rem.last_completed_at = now_utc
                base_freq = (rem.frequency or "").split(":", 1)[0]
                if base_freq == "daily":
                    rem.scheduled_at = rem.scheduled_at + timedelta(days=1)
                elif base_freq == "weekly":
                    rem.scheduled_at = rem.scheduled_at + timedelta(days=7)
                elif base_freq == "monthly":
                    rem.scheduled_at = rem.scheduled_at + timedelta(days=30)
                else:
                    rem.status = ReminderStatus.COMPLETED
                completed_reminder_ids.append(rid)
                logger.info(
                    "Voice-confirmed reminder completed for elder %s: %s (%s)",
                    access.elder_id,
                    rem.title,
                    rid,
                )
        completed_routine_ids: list[str] = []
        if decision.completed_routine_ids:
            routines_by_id = {str(rt.id): rt for rt in pending_routines}
            for rtid in decision.completed_routine_ids:
                routine = routines_by_id.get(rtid)
                if routine is None:
                    continue
                db.add(
                    RoutineCompletion(
                        routine_id=routine.id,
                        elder_user_id=access.elder_id,
                        completion_date=today_local,
                        status=RoutineCompletionStatus.COMPLETED,
                        note="Completed via Saathi check-in call",
                    )
                )
                completed_routine_ids.append(rtid)
                logger.info(
                    "Voice-confirmed routine completed for elder %s: %s (%s)",
                    access.elder_id,
                    routine.title,
                    rtid,
                )
        await db.commit()
        action = "CONTINUE"

    return CompanionTurnResponse(
        session_id=call.id,
        call_status=call.status.value,
        reply_text=decision.reply_text,
        intent=decision.intent,
        detected_language=decision.detected_language,
        severity=decision.severity,
        grievance_summary=decision.grievance_summary,
        action=action,  # type: ignore[arg-type]
        is_emergency=decision.is_emergency,
        urgency_level=decision.urgency_level,
        detected_symptoms=decision.detected_symptoms,
        transfer_details=transfer_details,
        completed_reminder_ids=locals().get("completed_reminder_ids", []),
        completed_routine_ids=locals().get("completed_routine_ids", []),
        should_end_call=decision.should_end_call,
    )


async def end_companion_session(
    db: AsyncSession,
    access: ElderAccessContext,
    session_id: uuid.UUID,
) -> VoiceCallResponse:
    call = await db.get(VoiceCall, session_id)
    if call is None or call.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Voice session not found.")

    now = datetime.now(UTC)
    if call.status == CallStatus.IN_CONVERSATION:
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.COMPLETED,
            event_source="ai_companion_session",
            payload={"ended_by": str(access.actor.user_id)},
        )
        call.completed_at = now
        call.outcome = CallOutcome.COMPLETED_NORMAL
        turns = await _load_turn_events(db, call.id)
        await process_completed_conversation(
            db,
            call=call,
            transcript_text=_format_transcript(turns),
        )
        await db.commit()
        await db.refresh(call)

    return VoiceCallResponse(
        id=call.id,
        elder_user_id=call.elder_user_id,
        schedule_id=call.schedule_id,
        scheduled_at=call.scheduled_at,
        initiated_at=call.initiated_at,
        completed_at=call.completed_at,
        call_type=call.call_type.value,
        language=call.language,
        status=call.status.value,
        duration_seconds=call.duration_seconds,
        outcome=call.outcome.value if call.outcome else None,
        retry_count=call.retry_count,
    )
