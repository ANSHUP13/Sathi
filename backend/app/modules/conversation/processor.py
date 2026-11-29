import logging
from datetime import UTC, datetime, timedelta

import httpx
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import get_settings
from app.core.permissions import is_consent_granted
from app.infrastructure.ai.base import ConversationOutcomeExtraction, LLMProvider, StubLLMProvider
from app.infrastructure.ai.companion import _extract_json_object
from app.infrastructure.database.models import (
    CallStatus,
    ConsentType,
    Conversation,
    MemoryType,
    UserMemory,
    VoiceCall,
)
from app.infrastructure.database.outbox import OutboxRepository
from app.modules.voice_companion.state_machine import VoiceCallStateMachine

logger = logging.getLogger(__name__)


async def _extract_outcome_with_gemini(
    *, transcript_text: str, language: str
) -> ConversationOutcomeExtraction | None:
    settings = get_settings()
    if not settings.gemini_api_key or not transcript_text.strip():
        return None

    prompt = (
        "Analyze this elder-care conversation transcript and extract structured learnings so Saathi AI "
        "remembers the elder's personality, likes/dislikes, health conditions, emotional traumas/sensitivities, "
        "and behavioral patterns for future calls.\n\n"
        "Return ONLY valid JSON with keys:\n"
        "- summary: string (2-3 sentence empathetic summary of the call)\n"
        "- mood_signal: integer 1-5 or null\n"
        "- energy_signal: integer 1-5 or null\n"
        "- loneliness_signal: boolean\n"
        "- reported_concerns: array of short strings\n"
        "- requested_family_callback: boolean\n"
        "- candidate_memories: array of up to 6 objects, each with:\n"
        '  * memory_type: one of "preference" (likes/dislikes/habits), "interest" (hobbies/topics), '
        '"concern" (health conditions/pain/emotional trauma/fears), "life_context" (family/behavior patterns), '
        '"action_item" (medicine/checkup follow-ups)\n'
        "  * memory_content: concise factual sentence (max 140 chars)\n\n"
        f"Language: {language}\n"
        f"Transcript:\n{transcript_text[:6000]}"
    )

    url = (
        f"https://generativelanguage.googleapis.com/v1beta/models/"
        f"{settings.gemini_model}:generateContent?key={settings.gemini_api_key}"
    )
    payload = {
        "contents": [{"role": "user", "parts": [{"text": prompt}]}],
        "generationConfig": {"temperature": 0.2, "responseMimeType": "application/json"},
    }
    try:
        async with httpx.AsyncClient(timeout=20.0) as client:
            resp = await client.post(url, json=payload)
            resp.raise_for_status()
            data = resp.json()
        raw_text = (
            data.get("candidates", [{}])[0]
            .get("content", {})
            .get("parts", [{}])[0]
            .get("text", "")
        )
        parsed = _extract_json_object(raw_text)
        if not parsed:
            return None

        memories_raw = parsed.get("candidate_memories") or []
        memories: list[dict[str, str]] = []
        for item in memories_raw:
            if isinstance(item, dict) and item.get("memory_content"):
                memories.append(
                    {
                        "memory_type": str(item.get("memory_type", "life_context")),
                        "memory_content": str(item["memory_content"]).strip()[:200],
                    }
                )

        return ConversationOutcomeExtraction(
            summary=str(parsed.get("summary") or f"Conversation conducted in {language}."),
            mood_signal=parsed.get("mood_signal") if isinstance(parsed.get("mood_signal"), int) else None,
            energy_signal=parsed.get("energy_signal") if isinstance(parsed.get("energy_signal"), int) else None,
            loneliness_signal=bool(parsed.get("loneliness_signal", False)),
            reported_concerns=[str(c) for c in (parsed.get("reported_concerns") or [])],
            requested_family_callback=bool(parsed.get("requested_family_callback", False)),
            candidate_memories=memories,
        )
    except (httpx.HTTPError, ValueError, KeyError, TypeError) as exc:
        logger.warning("Gemini outcome extraction failed (%s); falling back.", exc)
        return None


async def process_completed_conversation(
    db: AsyncSession,
    *,
    call: VoiceCall,
    transcript_text: str,
    llm_provider: LLMProvider | None = None,
) -> Conversation:
    """Extract structured signals, respect transcript retention consent, and persist memories."""
    existing = (
        await db.execute(select(Conversation).where(Conversation.voice_call_id == call.id))
    ).scalar_one_or_none()
    if existing is not None:
        return existing

    retain_transcript = await is_consent_granted(
        db, call.elder_user_id, ConsentType.TRANSCRIPT_RETENTION
    )

    extraction: ConversationOutcomeExtraction | None = None
    if llm_provider is not None:
        extraction = await llm_provider.extract_outcome(
            transcript_text=transcript_text, language=call.language
        )
    else:
        extraction = await _extract_outcome_with_gemini(
            transcript_text=transcript_text, language=call.language
        )
        if extraction is None:
            extraction = await StubLLMProvider().extract_outcome(
                transcript_text=transcript_text, language=call.language
            )

    now = datetime.now(UTC)
    conv = Conversation(
        elder_user_id=call.elder_user_id,
        voice_call_id=call.id,
        started_at=call.answered_at or call.initiated_at or call.scheduled_at,
        ended_at=call.completed_at or now,
        language=call.language,
        summary=extraction.summary,
        transcript_encrypted=transcript_text.encode("utf-8") if retain_transcript else None,
        structured_outcome_json={
            "mood_signal": extraction.mood_signal,
            "energy_signal": extraction.energy_signal,
            "loneliness_signal": extraction.loneliness_signal,
            "reported_concerns": extraction.reported_concerns,
            "requested_family_callback": extraction.requested_family_callback,
        },
        consent_snapshot_json={"transcript_retention": retain_transcript},
        retention_expires_at=(now + timedelta(days=90)) if retain_transcript else None,
    )
    db.add(conv)
    await db.flush()

    existing_mem_rows = (
        await db.execute(
            select(UserMemory.memory_content).where(UserMemory.elder_user_id == call.elder_user_id)
        )
    ).scalars().all()
    seen_contents = {c.strip().lower() for c in existing_mem_rows if c}

    for mem in extraction.candidate_memories[:6]:
        try:
            mem_type = MemoryType(mem.get("memory_type", "life_context"))
        except ValueError:
            mem_type = MemoryType.LIFE_CONTEXT
        content = mem.get("memory_content", "").strip()
        if content and content.lower() not in seen_contents:
            seen_contents.add(content.lower())
            db.add(
                UserMemory(
                    elder_user_id=call.elder_user_id,
                    source_conversation_id=conv.id,
                    memory_type=mem_type,
                    memory_content=content,
                    source="ai_extracted",
                )
            )

    if call.status in (CallStatus.COMPLETED, CallStatus.ESCALATION_REQUIRED):
        VoiceCallStateMachine.transition(
            db,
            call,
            CallStatus.PROCESSED,
            event_source="conversation_processor",
            payload={"conversation_id": str(conv.id)},
        )

    OutboxRepository(db).add_event(
        aggregate_type="conversation",
        aggregate_id=conv.id,
        event_type="CallCompleted",
        payload={
            "conversation_id": str(conv.id),
            "elder_user_id": str(call.elder_user_id),
            "requested_family_callback": extraction.requested_family_callback,
            "loneliness_signal": extraction.loneliness_signal,
        },
    )
    return conv
