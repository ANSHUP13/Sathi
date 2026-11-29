import uuid
from datetime import UTC, datetime
from typing import Any

from fastapi import APIRouter, Depends, Query, Response, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.pagination import parse_cursor_datetime
from app.core.permissions import (
    ElderAccessContext,
    require_consent,
    require_elder_self,
    require_permission,
    resolve_elder_access,
)
from app.infrastructure.database.models import (
    ConsentType,
    Conversation,
    UserMemory,
    VoiceCallEvent,
)
from app.infrastructure.database.session import get_db

router = APIRouter(prefix="/elders/{elder_id}", tags=["Voice & Conversations"])


class ConversationMessageResponse(BaseModel):
    role: str
    text: str
    created_at: datetime | None = None


class ConversationResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    voice_call_id: uuid.UUID | None
    started_at: datetime
    ended_at: datetime | None
    language: str
    summary: str | None
    structured_outcome: dict[str, Any]
    messages: list[ConversationMessageResponse] = []


class ConversationPageResponse(BaseModel):
    items: list[ConversationResponse]
    next_cursor: str | None = None


class UserMemoryResponse(BaseModel):
    id: uuid.UUID
    memory_type: str
    memory_content: str
    source: str
    created_at: datetime


class UserMemoryListResponse(BaseModel):
    items: list[UserMemoryResponse]


def _serialize_conversation(
    row: Conversation,
    messages: list[ConversationMessageResponse] | None = None,
) -> ConversationResponse:
    return ConversationResponse(
        id=row.id,
        elder_user_id=row.elder_user_id,
        voice_call_id=row.voice_call_id,
        started_at=row.started_at,
        ended_at=row.ended_at,
        language=row.language,
        summary=row.summary,
        structured_outcome=row.structured_outcome_json,
        messages=messages or [],
    )


async def _enforce_conversation_read(
    db: AsyncSession, access: ElderAccessContext
) -> None:
    if access.is_elder_self:
        return
    require_permission(access, "can_view_wellness")
    await require_consent(db, access.elder_id, ConsentType.FAMILY_WELLNESS_SHARING)


@router.get("/conversations", response_model=ConversationPageResponse)
async def list_conversations(
    cursor: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ConversationPageResponse:
    await _enforce_conversation_read(db, access)
    stmt = (
        select(Conversation)
        .where(
            Conversation.elder_user_id == access.elder_id,
            Conversation.deleted_at.is_(None),
        )
        .order_by(Conversation.started_at.desc(), Conversation.id.desc())
        .limit(limit + 1)
    )
    cursor_dt = parse_cursor_datetime(cursor)
    if cursor_dt is not None:
        stmt = stmt.where(Conversation.started_at < cursor_dt)

    rows = list((await db.execute(stmt)).scalars().all())
    next_cursor = None
    if len(rows) > limit:
        next_cursor = rows[limit - 1].started_at.isoformat()
        rows = rows[:limit]
    return ConversationPageResponse(
        items=[_serialize_conversation(r) for r in rows],
        next_cursor=next_cursor,
    )


@router.get("/conversations/{id}", response_model=ConversationResponse)
async def get_conversation(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ConversationResponse:
    await _enforce_conversation_read(db, access)
    conv = await db.get(Conversation, id)
    if conv is None or conv.elder_user_id != access.elder_id or conv.deleted_at is not None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Conversation not found.")

    messages: list[ConversationMessageResponse] = []
    if conv.voice_call_id is not None:
        stmt = (
            select(VoiceCallEvent)
            .where(
                VoiceCallEvent.voice_call_id == conv.voice_call_id,
                VoiceCallEvent.event_source == "ai_companion_turn",
            )
            .order_by(VoiceCallEvent.created_at.asc(), VoiceCallEvent.id.asc())
        )
        events = list((await db.execute(stmt)).scalars().all())
        for ev in events:
            text = str(ev.payload_json.get("text", "")).strip()
            if text:
                messages.append(
                    ConversationMessageResponse(
                        role=str(ev.payload_json.get("role", "user")),
                        text=text,
                        created_at=ev.created_at,
                    )
                )

    if not messages and conv.transcript_encrypted is not None:
        raw_transcript = conv.transcript_encrypted.decode("utf-8", errors="replace")
        for line in raw_transcript.splitlines():
            stripped = line.strip()
            if not stripped:
                continue
            if stripped.startswith("Saathi:"):
                messages.append(
                    ConversationMessageResponse(
                        role="assistant",
                        text=stripped.removeprefix("Saathi:").strip(),
                    )
                )
            elif stripped.startswith("Elder:"):
                messages.append(
                    ConversationMessageResponse(
                        role="user",
                        text=stripped.removeprefix("Elder:").strip(),
                    )
                )
            else:
                messages.append(ConversationMessageResponse(role="user", text=stripped))

    return _serialize_conversation(conv, messages=messages)


@router.delete("/conversations/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_conversation(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    require_elder_self(access)
    conv = await db.get(Conversation, id)
    if conv is None or conv.elder_user_id != access.elder_id or conv.deleted_at is not None:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Conversation not found.")

    conv.deleted_at = datetime.now(UTC)
    conv.transcript_encrypted = None
    conv.summary = None
    await db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/memories", response_model=UserMemoryListResponse)
async def list_memories(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> UserMemoryListResponse:
    require_elder_self(access)
    stmt = (
        select(UserMemory)
        .where(UserMemory.elder_user_id == access.elder_id)
        .order_by(UserMemory.updated_at.desc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return UserMemoryListResponse(
        items=[
            UserMemoryResponse(
                id=m.id,
                memory_type=m.memory_type.value,
                memory_content=m.memory_content,
                source=m.source,
                created_at=m.created_at,
            )
            for m in rows
        ]
    )


@router.delete("/memories/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_memory(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    require_elder_self(access)
    mem = await db.get(UserMemory, id)
    if mem is None or mem.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Memory not found.")
    await db.delete(mem)
    await db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
