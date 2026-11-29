"""Phase 2 voice companion tables

Revision ID: 0002_phase2_voice_companion
Revises: 0001_phase1_foundation
Create Date: 2026-11-28
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002_phase2_voice_companion"
down_revision: str | None = "0001_phase1_foundation"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    call_frequency_type = sa.Enum(
        "daily", "weekly_days", "twice_daily", "one_time", name="call_frequency_type"
    )
    call_type = sa.Enum(
        "scheduled_checkin", "health_followup", "user_requested", "retry", name="call_type"
    )
    call_status = sa.Enum(
        "scheduled",
        "queued",
        "initiating",
        "ringing",
        "answered",
        "in_conversation",
        "completed",
        "no_answer",
        "failed",
        "retry_scheduled",
        "terminal_failure",
        "escalation_required",
        "processed",
        "cancelled",
        name="call_status",
    )
    call_outcome = sa.Enum(
        "completed_normal",
        "user_ended_early",
        "no_answer",
        "busy",
        "unreachable",
        "provider_error",
        "escalation_triggered",
        "opted_out",
        name="call_outcome",
    )
    memory_type = sa.Enum(
        "preference", "interest", "concern", "action_item", "life_context", name="memory_type"
    )

    op.create_table(
        "call_schedules",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column(
            "elder_user_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("frequency_type", call_frequency_type, nullable=False),
        sa.Column("preferred_time_local", sa.Time(), nullable=False),
        sa.Column("timezone", sa.String(64), nullable=False),
        sa.Column("days_of_week", sa.JSON(), nullable=False),
        sa.Column("quiet_hours_start", sa.Time(), nullable=False),
        sa.Column("quiet_hours_end", sa.Time(), nullable=False),
        sa.Column("max_duration_seconds", sa.SmallInteger(), nullable=False),
        sa.Column("retry_policy_json", sa.JSON(), nullable=False),
        sa.Column("is_active", sa.Boolean(), nullable=False),
        sa.Column("next_run_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint(
            "max_duration_seconds BETWEEN 60 AND 1800",
            name="chk_call_schedule_max_duration",
        ),
    )

    op.create_table(
        "voice_calls",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column(
            "elder_user_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "schedule_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("call_schedules.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("initiated_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("answered_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("completed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("call_type", call_type, nullable=False),
        sa.Column("language", sa.String(16), nullable=False),
        sa.Column("provider", sa.String(40), nullable=True),
        sa.Column("provider_call_id", sa.String(128), nullable=True),
        sa.Column("idempotency_key", sa.String(160), unique=True, nullable=False),
        sa.Column("status", call_status, nullable=False),
        sa.Column("duration_seconds", sa.SmallInteger(), nullable=True),
        sa.Column("outcome", call_outcome, nullable=True),
        sa.Column("failure_reason", sa.Text(), nullable=True),
        sa.Column("retry_count", sa.SmallInteger(), nullable=False),
        sa.Column("cost_micros", sa.BigInteger(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("idx_voice_calls_elder_sched", "voice_calls", ["elder_user_id", "scheduled_at"])

    op.create_table(
        "voice_call_events",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column(
            "voice_call_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("voice_calls.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("from_status", call_status, nullable=True),
        sa.Column("to_status", call_status, nullable=False),
        sa.Column("event_source", sa.String(64), nullable=False),
        sa.Column("payload_json", sa.JSON(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "conversations",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column(
            "elder_user_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "voice_call_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("voice_calls.id", ondelete="SET NULL"),
            unique=True,
            nullable=True,
        ),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("ended_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("language", sa.String(16), nullable=False),
        sa.Column("summary", sa.Text(), nullable=True),
        sa.Column("transcript_encrypted", sa.LargeBinary(), nullable=True),
        sa.Column("structured_outcome_json", sa.JSON(), nullable=False),
        sa.Column("consent_snapshot_json", sa.JSON(), nullable=False),
        sa.Column("retention_expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
    )

    op.create_table(
        "user_memories",
        sa.Column("id", sa.Uuid(as_uuid=True), primary_key=True),
        sa.Column(
            "elder_user_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("users.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "source_conversation_id",
            sa.Uuid(as_uuid=True),
            sa.ForeignKey("conversations.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column("memory_type", memory_type, nullable=False),
        sa.Column("memory_content", sa.Text(), nullable=False),
        sa.Column("source", sa.String(32), nullable=False),
        sa.Column("confidence", sa.Numeric(3, 2), nullable=False),
        sa.Column("consent_status", sa.Boolean(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )


def downgrade() -> None:
    op.drop_table("user_memories")
    op.drop_table("conversations")
    op.drop_table("voice_call_events")
    op.drop_index("idx_voice_calls_elder_sched", table_name="voice_calls")
    op.drop_table("voice_calls")
    op.drop_table("call_schedules")
