"""Phases 3-6 wellness, routines, health, family engagement, notifications, emergency

Revision ID: 0003_phases3_to_6_care_modules
Revises: 0002_phase2_voice_companion
Create Date: 2026-11-28
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0003_phases3_to_6_care_modules"
down_revision: str | None = "0002_phase2_voice_companion"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    checkin_source = sa.Enum(
        "mobile_app", "voice_call", "caretaker_assisted", name="checkin_source"
    )
    routine_category = sa.Enum(
        "walking", "hydration", "sleep", "medication_habit", "hobby", "social", "other",
        name="routine_category",
    )
    routine_completion_status = sa.Enum(
        "completed", "skipped", name="routine_completion_status"
    )
    appointment_status = sa.Enum(
        "scheduled", "completed", "rescheduled", "cancelled", "missed",
        name="appointment_status",
    )
    reminder_type = sa.Enum(
        "medication", "checkup", "screening", "vaccination", "follow_up", "custom",
        name="reminder_type",
    )
    reminder_source = sa.Enum("user", "caretaker", "clinician_note", name="reminder_source")
    reminder_status = sa.Enum(
        "active", "completed", "rescheduled", "paused", "cancelled", name="reminder_status"
    )
    engagement_type = sa.Enum("call", "visit", "occasion", name="engagement_type")
    engagement_status = sa.Enum(
        "suggested", "scheduled", "reminded", "completed", "rescheduled", "dismissed",
        name="engagement_status",
    )
    engagement_source = sa.Enum(
        "schedule", "elder_request", "wellness_nudge", "occasion", name="engagement_source"
    )
    notification_channel = sa.Enum("push", "sms", "voice", "in_app", name="notification_channel")
    notification_status = sa.Enum(
        "pending", "queued", "sent", "delivered", "acknowledged", "failed", "suppressed",
        name="notification_status",
    )
    emergency_trigger_type = sa.Enum(
        "sos_button", "voice_request", "caretaker_call_request", name="emergency_trigger_type"
    )
    emergency_status = sa.Enum(
        "triggered",
        "notifying_primary",
        "acknowledged",
        "escalated_secondary",
        "resolved",
        "cancelled_false_alarm",
        name="emergency_status",
    )

    op.create_table(
        "wellness_checkins",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("checkin_date", sa.Date(), nullable=False),
        sa.Column("mood", sa.SmallInteger(), nullable=True),
        sa.Column("energy", sa.SmallInteger(), nullable=True),
        sa.Column("stress", sa.SmallInteger(), nullable=True),
        sa.Column("sleep_quality", sa.SmallInteger(), nullable=True),
        sa.Column("social_connection", sa.SmallInteger(), nullable=True),
        sa.Column("note", sa.Text(), nullable=True),
        sa.Column("source", checkin_source, nullable=False),
        sa.Column("client_mutation_id", sa.Uuid(as_uuid=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("elder_user_id", "checkin_date", name="uq_wellness_elder_date"),
    )

    op.create_table(
        "routines",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("title", sa.String(120), nullable=False),
        sa.Column("category", routine_category, nullable=False),
        sa.Column("preferred_time_local", sa.Time(), nullable=True),
        sa.Column("frequency", sa.String(32), nullable=False),
        sa.Column("is_active", sa.Boolean(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "routine_completions",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("routine_id", sa.Uuid(as_uuid=True), sa.ForeignKey("routines.id", ondelete="CASCADE"), nullable=False),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("completion_date", sa.Date(), nullable=False),
        sa.Column("status", routine_completion_status, nullable=False),
        sa.Column("note", sa.Text(), nullable=True),
        sa.Column("client_mutation_id", sa.Uuid(as_uuid=True), nullable=True),
        sa.Column("recorded_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("routine_id", "completion_date", name="uq_routine_completion_date"),
    )

    op.create_table(
        "health_profiles",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), unique=True, nullable=False),
        sa.Column("medical_conditions_json", sa.JSON(), nullable=False),
        sa.Column("allergies_json", sa.JSON(), nullable=False),
        sa.Column("medications_json", sa.JSON(), nullable=False),
        sa.Column("preferred_doctor_json", sa.JSON(), nullable=False),
        sa.Column("preferred_hospital_json", sa.JSON(), nullable=False),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "health_appointments",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("provider_name", sa.String(160), nullable=False),
        sa.Column("specialty", sa.String(100), nullable=True),
        sa.Column("location", sa.Text(), nullable=True),
        sa.Column("appointment_type", sa.String(64), nullable=False),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("follow_up_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("status", appointment_status, nullable=False),
        sa.Column("reminder_config_json", sa.JSON(), nullable=False),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "health_reminders",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("appointment_id", sa.Uuid(as_uuid=True), sa.ForeignKey("health_appointments.id", ondelete="SET NULL"), nullable=True),
        sa.Column("reminder_type", reminder_type, nullable=False),
        sa.Column("title", sa.String(160), nullable=False),
        sa.Column("description", sa.Text(), nullable=True),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("frequency", sa.String(40), nullable=False),
        sa.Column("source", reminder_source, nullable=False),
        sa.Column("status", reminder_status, nullable=False),
        sa.Column("last_completed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "family_engagements",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("caretaker_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="SET NULL"), nullable=True),
        sa.Column("engagement_type", engagement_type, nullable=False),
        sa.Column("title", sa.String(160), nullable=False),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("completed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("status", engagement_status, nullable=False),
        sa.Column("source", engagement_source, nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "notification_preferences",
        sa.Column("user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), primary_key=True),
        sa.Column("push_enabled", sa.Boolean(), nullable=False),
        sa.Column("sms_enabled", sa.Boolean(), nullable=False),
        sa.Column("quiet_hours_start", sa.Time(), nullable=False),
        sa.Column("quiet_hours_end", sa.Time(), nullable=False),
        sa.Column("max_daily_non_emergency", sa.SmallInteger(), nullable=False),
        sa.Column("preferences_json", sa.JSON(), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "notifications",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=True),
        sa.Column("notification_type", sa.String(64), nullable=False),
        sa.Column("channel", notification_channel, nullable=False),
        sa.Column("title", sa.String(160), nullable=False),
        sa.Column("body", sa.Text(), nullable=False),
        sa.Column("payload_json", sa.JSON(), nullable=False),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("sent_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("acknowledged_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("delivery_status", notification_status, nullable=False),
        sa.Column("provider_message_id", sa.String(128), nullable=True),
        sa.Column("retry_count", sa.SmallInteger(), nullable=False),
        sa.Column("idempotency_key", sa.String(160), unique=True, nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "emergency_events",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("elder_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False),
        sa.Column("triggered_by_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="RESTRICT"), nullable=False),
        sa.Column("trigger_type", emergency_trigger_type, nullable=False),
        sa.Column("location_json", sa.JSON(), nullable=True),
        sa.Column("status", emergency_status, nullable=False),
        sa.Column("idempotency_key", sa.String(160), unique=True, nullable=False),
        sa.Column("acknowledged_by_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="SET NULL"), nullable=True),
        sa.Column("acknowledged_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("resolved_by_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="SET NULL"), nullable=True),
        sa.Column("resolved_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("resolution_note", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "emergency_dispatches",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column("emergency_event_id", sa.Uuid(as_uuid=True), sa.ForeignKey("emergency_events.id", ondelete="CASCADE"), nullable=False),
        sa.Column("care_contact_id", sa.Uuid(as_uuid=True), sa.ForeignKey("care_contacts.id", ondelete="SET NULL"), nullable=True),
        sa.Column("caretaker_user_id", sa.Uuid(as_uuid=True), sa.ForeignKey("users.id", ondelete="SET NULL"), nullable=True),
        sa.Column("channel", notification_channel, nullable=False),
        sa.Column("recipient_address", sa.String(64), nullable=False),
        sa.Column("escalation_tier", sa.SmallInteger(), nullable=False),
        sa.Column("delivery_status", notification_status, nullable=False),
        sa.Column("provider_ref", sa.String(128), nullable=True),
        sa.Column("sent_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("acknowledged_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint("escalation_tier IN (1, 2)", name="chk_emergency_dispatch_tier"),
    )


def downgrade() -> None:
    op.drop_table("emergency_dispatches")
    op.drop_table("emergency_events")
    op.drop_table("notifications")
    op.drop_table("notification_preferences")
    op.drop_table("family_engagements")
    op.drop_table("health_reminders")
    op.drop_table("health_appointments")
    op.drop_table("health_profiles")
    op.drop_table("routine_completions")
    op.drop_table("routines")
    op.drop_table("wellness_checkins")
