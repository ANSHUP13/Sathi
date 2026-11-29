import uuid
from datetime import datetime, time
from typing import Any, Literal

from pydantic import BaseModel, Field


class CallScheduleInput(BaseModel):
    frequency_type: Literal["daily", "weekly_days", "twice_daily", "one_time"] = "daily"
    preferred_time_local: time
    timezone: str = Field(default="Asia/Kolkata", max_length=64)
    days_of_week: list[int] = Field(default_factory=lambda: [1, 2, 3, 4, 5, 6, 7])
    quiet_hours_start: time = time(21, 0)
    quiet_hours_end: time = time(8, 0)
    max_duration_seconds: int = Field(default=600, ge=60, le=1800)


class CallSchedulePatch(BaseModel):
    preferred_time_local: time | None = None
    days_of_week: list[int] | None = None
    quiet_hours_start: time | None = None
    quiet_hours_end: time | None = None
    max_duration_seconds: int | None = Field(default=None, ge=60, le=1800)
    is_active: bool | None = None


class CallScheduleResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    frequency_type: str
    preferred_time_local: time
    timezone: str
    days_of_week: list[int]
    quiet_hours_start: time
    quiet_hours_end: time
    max_duration_seconds: int
    is_active: bool
    next_run_at: datetime | None


class CallScheduleListResponse(BaseModel):
    items: list[CallScheduleResponse]


class VoiceCallResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    schedule_id: uuid.UUID | None
    scheduled_at: datetime
    initiated_at: datetime | None
    completed_at: datetime | None
    call_type: str
    language: str
    status: str
    duration_seconds: int | None
    outcome: str | None
    retry_count: int


class VoiceCallPageResponse(BaseModel):
    items: list[VoiceCallResponse]
    next_cursor: str | None = None


class TelephonyWebhookPayload(BaseModel):
    provider_call_id: str
    event_type: Literal[
        "ringing",
        "answered",
        "in_conversation",
        "completed",
        "no_answer",
        "failed",
        "escalation_required",
    ]
    duration_seconds: int | None = Field(default=None, ge=0)
    outcome: Literal[
        "completed_normal",
        "user_ended_early",
        "no_answer",
        "busy",
        "unreachable",
        "provider_error",
        "escalation_triggered",
        "opted_out",
    ] | None = None
    failure_reason: str | None = None
    transcript_text: str | None = None
    metadata: dict[str, Any] = Field(default_factory=dict)


class CompanionSessionStartRequest(BaseModel):
    language: str | None = Field(default=None, max_length=16)
    session_mode: Literal["manual", "proactive_checkin", "reminder_call"] = "manual"
    reminder_title: str | None = Field(default=None, max_length=200)


class CompanionSessionStartResponse(BaseModel):
    session_id: uuid.UUID
    elder_user_id: uuid.UUID
    language: str
    status: str
    greeting_text: str
    representative_name: str | None = None
    representative_phone_e164: str | None = None


class CompanionTurnRequest(BaseModel):
    user_text: str = Field(min_length=1, max_length=2000)
    language: str | None = Field(default=None, max_length=16)
    location: dict[str, Any] | None = None


class EmergencyTransferDetails(BaseModel):
    emergency_event_id: uuid.UUID
    emergency_status: str
    urgency_level: str
    transfer_reason: str
    detected_symptoms: list[str]
    latest_user_utterance: str
    representative_name: str
    representative_relationship: str | None = None
    representative_phone_e164: str | None = None
    elder_name: str
    elder_phone_e164: str | None = None
    preferred_language: str
    city: str | None = None
    medical_conditions: list[str] = Field(default_factory=list)
    allergies: list[str] = Field(default_factory=list)
    preferred_hospital: str | None = None
    health_notes: str | None = None
    handoff_summary_text: str
    dispatched_contacts_count: int = 0


class CompanionTurnResponse(BaseModel):
    session_id: uuid.UUID
    call_status: str
    reply_text: str
    intent: str
    detected_language: str = "en-IN"
    severity: str = "normal"
    grievance_summary: str | None = None
    action: Literal["CONTINUE", "TRANSFER_TO_HUMAN"]
    is_emergency: bool
    urgency_level: str
    detected_symptoms: list[str] = Field(default_factory=list)
    transfer_details: EmergencyTransferDetails | None = None
    completed_reminder_ids: list[str] = Field(default_factory=list)
    completed_routine_ids: list[str] = Field(default_factory=list)
    should_end_call: bool = False
