import uuid

from fastapi import APIRouter, Depends, Header, Query, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.permissions import ElderAccessContext, resolve_elder_access
from app.core.rate_limit import rate_limit
from app.infrastructure.database.session import get_db
from app.modules.voice_companion import companion_service, service
from app.modules.voice_companion.schemas import (
    CallScheduleInput,
    CallScheduleListResponse,
    CallSchedulePatch,
    CallScheduleResponse,
    CompanionSessionStartRequest,
    CompanionSessionStartResponse,
    CompanionTurnRequest,
    CompanionTurnResponse,
    TelephonyWebhookPayload,
    VoiceCallPageResponse,
    VoiceCallResponse,
)

router = APIRouter(tags=["Voice & Conversations"])


@router.get("/elders/{elder_id}/voice/schedules", response_model=CallScheduleListResponse)
async def list_schedules(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CallScheduleListResponse:
    return CallScheduleListResponse(items=await service.list_schedules(db, access))


@router.post(
    "/elders/{elder_id}/voice/schedules",
    response_model=CallScheduleResponse,
    status_code=status.HTTP_201_CREATED,
)
async def create_schedule(
    payload: CallScheduleInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CallScheduleResponse:
    return await service.create_schedule(db, access, payload)


@router.patch("/elders/{elder_id}/voice/schedules/{id}", response_model=CallScheduleResponse)
async def update_schedule(
    id: uuid.UUID,
    payload: CallSchedulePatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CallScheduleResponse:
    return await service.update_schedule(db, access, id, payload)


@router.delete("/elders/{elder_id}/voice/schedules/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_schedule(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> None:
    await service.delete_schedule(db, access, id)


@router.get("/elders/{elder_id}/voice/calls", response_model=VoiceCallPageResponse)
async def list_calls(
    cursor: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallPageResponse:
    return await service.list_calls(db, access, cursor, limit)


@router.post(
    "/elders/{elder_id}/voice/calls/trigger",
    response_model=VoiceCallResponse,
    status_code=status.HTTP_202_ACCEPTED,
)
async def trigger_call(
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await service.trigger_immediate_call(db, access, idempotency_key)


@router.get("/elders/{elder_id}/voice/calls/{id}", response_model=VoiceCallResponse)
async def get_call(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await service.get_call(db, access, id)


@router.post(
    "/elders/{elder_id}/voice/calls/{id}/retry",
    response_model=VoiceCallResponse,
    status_code=status.HTTP_202_ACCEPTED,
)
async def retry_call(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await service.retry_call(db, access, id)


@router.post("/elders/{elder_id}/voice/calls/{id}/cancel", response_model=VoiceCallResponse)
async def cancel_call(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await service.cancel_call(db, access, id)


@router.post(
    "/elders/{elder_id}/voice/companion/sessions",
    response_model=CompanionSessionStartResponse,
    status_code=status.HTTP_201_CREATED,
)
async def start_companion_session(
    payload: CompanionSessionStartRequest | None = None,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CompanionSessionStartResponse:
    return await companion_service.start_companion_session(db, access, payload)


@router.post(
    "/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
    response_model=CompanionTurnResponse,
    dependencies=[Depends(rate_limit(scope="companion_turn", max_requests=30, window_seconds=60))],
)
async def submit_companion_turn(
    session_id: uuid.UUID,
    payload: CompanionTurnRequest,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CompanionTurnResponse:
    return await companion_service.submit_companion_turn(db, access, session_id, payload)


@router.post(
    "/elders/{elder_id}/voice/companion/sessions/{session_id}/end",
    response_model=VoiceCallResponse,
)
async def end_companion_session(
    session_id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await companion_service.end_companion_session(db, access, session_id)


@router.post("/webhooks/telephony/{provider}", response_model=VoiceCallResponse)
async def telephony_webhook(
    provider: str,
    payload: TelephonyWebhookPayload,
    db: AsyncSession = Depends(get_db),
) -> VoiceCallResponse:
    return await service.handle_telephony_webhook(db, provider, payload)
