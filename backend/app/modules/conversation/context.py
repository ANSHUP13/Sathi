import uuid
from dataclasses import dataclass

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.infrastructure.database.models import Conversation, UserMemory, UserProfile

MAX_CONTEXT_CHARS = 5500  # Conservative <= 1,500 token budget


@dataclass(frozen=True)
class CallContextBundle:
    elder_user_id: uuid.UUID
    display_name: str
    preferred_name: str | None
    language: str
    system_prompt: str
    memories: list[str]
    recent_summaries: list[str]


async def build_call_context_bundle(db: AsyncSession, elder_id: uuid.UUID) -> CallContextBundle:
    """Assemble compact, consent-aware context capped within the token budget."""
    profile = await db.get(UserProfile, elder_id)
    display_name = profile.display_name if profile else "Friend"
    preferred_name = profile.preferred_name if profile else None
    language = profile.preferred_language if profile else "hi-IN"

    mem_stmt = (
        select(UserMemory)
        .where(UserMemory.elder_user_id == elder_id, UserMemory.consent_status.is_(True))
        .order_by(UserMemory.updated_at.desc())
        .limit(20)
    )
    mem_rows = list((await db.execute(mem_stmt)).scalars().all())

    conv_stmt = (
        select(Conversation)
        .where(
            Conversation.elder_user_id == elder_id,
            Conversation.deleted_at.is_(None),
            Conversation.summary.is_not(None),
        )
        .order_by(Conversation.started_at.desc())
        .limit(5)
    )
    conv_rows = list((await db.execute(conv_stmt)).scalars().all())

    memories: list[str] = []
    summaries: list[str] = []
    budget = MAX_CONTEXT_CHARS

    for m in mem_rows:
        entry = f"[{m.memory_type.value}] {m.memory_content}"
        if len(entry) <= budget:
            memories.append(entry)
            budget -= len(entry)

    for c in conv_rows:
        if c.summary and len(c.summary) <= budget:
            summaries.append(c.summary)
            budget -= len(c.summary)

    name_to_use = preferred_name or display_name
    system_prompt = (
        f"You are Saathi, a compassionate, attentive personal caretaker for {name_to_use} "
        f"(preferred language: {language}). Speak warmly like a caring family member or trusted nurse "
        "in a natural, human conversational style (like Gemini/ChatGPT, never stiff or robotic). "
        "Always reply in the exact same language and script the elder uses in their message. "
        "Remember and adapt to their learned memories (likes, dislikes, favorite topics, health conditions, "
        "emotional sensitivities/traumas, and behavioral patterns) naturally in your tone and suggestions, "
        "without sounding mechanical. "
        "Listen patiently to any physical discomfort, loneliness, or personal grievances, console them "
        "with genuine empathy, gently check on their comfort (water, rest, food, medicines), and never "
        "diagnose or prescribe medications. If there is any emergency, abuse/neglect, severe distress, "
        "or serious unresolved grievance that needs human caretaker attention, comfort them immediately "
        "and escalate to the human caretaker/representative with full details."
    )

    return CallContextBundle(
        elder_user_id=elder_id,
        display_name=display_name,
        preferred_name=preferred_name,
        language=language,
        system_prompt=system_prompt,
        memories=memories,
        recent_summaries=summaries,
    )
