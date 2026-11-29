from typing import Any

from fastapi import status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.infrastructure.database.models import CallStatus, VoiceCall, VoiceCallEvent

ALLOWED_TRANSITIONS: dict[CallStatus, set[CallStatus]] = {
    CallStatus.SCHEDULED: {CallStatus.QUEUED, CallStatus.CANCELLED},
    CallStatus.QUEUED: {CallStatus.INITIATING, CallStatus.CANCELLED},
    CallStatus.INITIATING: {CallStatus.RINGING, CallStatus.FAILED, CallStatus.CANCELLED},
    CallStatus.RINGING: {
        CallStatus.ANSWERED,
        CallStatus.NO_ANSWER,
        CallStatus.FAILED,
        CallStatus.CANCELLED,
    },
    CallStatus.ANSWERED: {
        CallStatus.IN_CONVERSATION,
        CallStatus.COMPLETED,
        CallStatus.FAILED,
    },
    CallStatus.IN_CONVERSATION: {
        CallStatus.COMPLETED,
        CallStatus.ESCALATION_REQUIRED,
        CallStatus.FAILED,
    },
    CallStatus.NO_ANSWER: {CallStatus.RETRY_SCHEDULED, CallStatus.TERMINAL_FAILURE},
    CallStatus.FAILED: {CallStatus.RETRY_SCHEDULED, CallStatus.TERMINAL_FAILURE},
    CallStatus.RETRY_SCHEDULED: {CallStatus.QUEUED, CallStatus.CANCELLED},
    CallStatus.COMPLETED: {CallStatus.PROCESSED},
    CallStatus.ESCALATION_REQUIRED: {CallStatus.PROCESSED},
    CallStatus.TERMINAL_FAILURE: {CallStatus.QUEUED},  # manual retry
    CallStatus.PROCESSED: set(),
    CallStatus.CANCELLED: set(),
}


class VoiceCallStateMachine:
    """Enforces legal VoiceCall state transitions and records audit events."""

    @staticmethod
    def transition(
        db: AsyncSession,
        call: VoiceCall,
        target_status: CallStatus,
        *,
        event_source: str,
        payload: dict[str, Any] | None = None,
    ) -> None:
        current = call.status
        if target_status not in ALLOWED_TRANSITIONS.get(current, set()):
            raise AppError(
                status.HTTP_400_BAD_REQUEST,
                "INVALID_STATE_TRANSITION",
                f"Cannot transition voice call from {current.value} to {target_status.value}.",
            )

        call.status = target_status
        db.add(
            VoiceCallEvent(
                voice_call_id=call.id,
                from_status=current,
                to_status=target_status,
                event_source=event_source,
                payload_json=payload or {},
            )
        )
