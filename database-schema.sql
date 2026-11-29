-- =============================================================================
-- SAATHI (साथी) - PostgreSQL Database Schema
-- Target Version: PostgreSQL 16+
-- Aligns with: product-hld.md (v1.0) & product-lld.md (v1.0)
-- =============================================================================

BEGIN;

CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS citext;

-- -----------------------------------------------------------------------------
-- 1. ENUM TYPES
-- -----------------------------------------------------------------------------

CREATE TYPE account_type AS ENUM ('elder', 'caretaker', 'admin');
CREATE TYPE user_status AS ENUM ('pending_verification', 'active', 'suspended', 'deleted');

CREATE TYPE care_role AS ENUM ('primary_caretaker', 'secondary_caretaker', 'family_member');
CREATE TYPE care_relationship_status AS ENUM ('pending', 'active', 'declined', 'revoked');

CREATE TYPE consent_type AS ENUM (
    'ai_voice_calls',
    'transcript_retention',
    'raw_audio_recording',
    'family_wellness_sharing',
    'emergency_location_sharing',
    'health_data_sharing'
);

CREATE TYPE call_frequency_type AS ENUM ('daily', 'weekly_days', 'twice_daily', 'one_time');
CREATE TYPE call_type AS ENUM ('scheduled_checkin', 'health_followup', 'user_requested', 'retry');
CREATE TYPE call_status AS ENUM (
    'scheduled',
    'queued',
    'initiating',
    'ringing',
    'answered',
    'in_conversation',
    'completed',
    'no_answer',
    'failed',
    'retry_scheduled',
    'terminal_failure',
    'escalation_required',
    'processed',
    'cancelled'
);
CREATE TYPE call_outcome AS ENUM (
    'completed_normal',
    'user_ended_early',
    'no_answer',
    'busy',
    'unreachable',
    'provider_error',
    'escalation_triggered',
    'opted_out'
);

CREATE TYPE memory_type AS ENUM ('preference', 'interest', 'concern', 'action_item', 'life_context');
CREATE TYPE checkin_source AS ENUM ('mobile_app', 'voice_call', 'caretaker_assisted');

CREATE TYPE routine_category AS ENUM (
    'walking',
    'hydration',
    'sleep',
    'medication_habit',
    'hobby',
    'social',
    'other'
);
CREATE TYPE routine_completion_status AS ENUM ('completed', 'skipped');

CREATE TYPE appointment_status AS ENUM ('scheduled', 'completed', 'rescheduled', 'cancelled', 'missed');
CREATE TYPE reminder_type AS ENUM ('medication', 'checkup', 'screening', 'vaccination', 'follow_up', 'custom');
CREATE TYPE reminder_source AS ENUM ('user', 'caretaker', 'clinician_note');
CREATE TYPE reminder_status AS ENUM ('active', 'completed', 'rescheduled', 'paused', 'cancelled');

CREATE TYPE engagement_type AS ENUM ('call', 'visit', 'occasion');
CREATE TYPE engagement_status AS ENUM ('suggested', 'scheduled', 'reminded', 'completed', 'rescheduled', 'dismissed');
CREATE TYPE engagement_source AS ENUM ('schedule', 'elder_request', 'wellness_nudge', 'occasion');

CREATE TYPE notification_channel AS ENUM ('push', 'sms', 'voice', 'in_app');
CREATE TYPE notification_status AS ENUM (
    'pending',
    'queued',
    'sent',
    'delivered',
    'acknowledged',
    'failed',
    'suppressed'
);

CREATE TYPE emergency_trigger_type AS ENUM ('sos_button', 'voice_request', 'caretaker_call_request');
CREATE TYPE emergency_status AS ENUM (
    'triggered',
    'notifying_primary',
    'acknowledged',
    'escalated_secondary',
    'resolved',
    'cancelled_false_alarm'
);

CREATE TYPE subscription_plan AS ENUM ('pilot_free', 'family_basic', 'family_plus');
CREATE TYPE subscription_status AS ENUM ('trialing', 'active', 'past_due', 'cancelled', 'expired');
CREATE TYPE outbox_status AS ENUM ('pending', 'dispatched', 'failed');

-- -----------------------------------------------------------------------------
-- 2. UTILITY TRIGGER FUNCTION FOR updated_at
-- -----------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- -----------------------------------------------------------------------------
-- 3. IDENTITY, SESSIONS & USER PROFILES
-- -----------------------------------------------------------------------------

CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email           CITEXT UNIQUE,
    phone_e164      VARCHAR(20) UNIQUE,
    password_hash   TEXT,
    identity_sub    VARCHAR(255) UNIQUE,
    account_type    account_type NOT NULL DEFAULT 'elder',
    status          user_status NOT NULL DEFAULT 'pending_verification',
    last_login_at   TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted_at      TIMESTAMPTZ,
    CONSTRAINT chk_users_contact_present CHECK (email IS NOT NULL OR phone_e164 IS NOT NULL),
    CONSTRAINT chk_users_phone_e164 CHECK (phone_e164 IS NULL OR phone_e164 ~ '^\+[1-9][0-9]{6,14}$')
);

CREATE TRIGGER trg_users_updated_at
    BEFORE UPDATE ON users FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE refresh_tokens (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    session_id      UUID NOT NULL,
    token_hash      CHAR(64) NOT NULL UNIQUE,
    device_id       VARCHAR(128) NOT NULL,
    device_name     VARCHAR(128),
    expires_at      TIMESTAMPTZ NOT NULL,
    revoked_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_refresh_tokens_user_active
    ON refresh_tokens (user_id, session_id)
    WHERE revoked_at IS NULL;

CREATE TABLE user_devices (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_id       VARCHAR(128) NOT NULL,
    platform        VARCHAR(20) NOT NULL DEFAULT 'android',
    fcm_token       TEXT,
    app_version     VARCHAR(32),
    last_seen_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, device_id)
);

CREATE TRIGGER trg_user_devices_updated_at
    BEFORE UPDATE ON user_devices FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE user_profiles (
    user_id             UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    display_name        VARCHAR(120) NOT NULL,
    preferred_name      VARCHAR(80),
    date_of_birth       DATE,
    timezone            VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata',
    preferred_language  VARCHAR(16) NOT NULL DEFAULT 'hi-IN',
    address_json        JSONB NOT NULL DEFAULT '{}'::jsonb,
    preferences_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_user_profiles_updated_at
    BEFORE UPDATE ON user_profiles FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- -----------------------------------------------------------------------------
-- 4. CONSENT MANAGEMENT
-- -----------------------------------------------------------------------------

CREATE TABLE user_consents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    consent_type    consent_type NOT NULL,
    granted         BOOLEAN NOT NULL DEFAULT FALSE,
    version         VARCHAR(32) NOT NULL DEFAULT '1.0',
    granted_at      TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, consent_type)
);

CREATE TRIGGER trg_user_consents_updated_at
    BEFORE UPDATE ON user_consents FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- -----------------------------------------------------------------------------
-- 5. CARE NETWORK & CARE CONTACTS
-- -----------------------------------------------------------------------------

CREATE TABLE care_relationships (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    caretaker_user_id       UUID REFERENCES users(id) ON DELETE SET NULL,
    invited_contact         VARCHAR(255) NOT NULL, -- phone_e164 or email
    relationship            VARCHAR(64) NOT NULL,  -- e.g. daughter, son, spouse, caregiver
    role                    care_role NOT NULL DEFAULT 'family_member',
    status                  care_relationship_status NOT NULL DEFAULT 'pending',
    permissions_json        JSONB NOT NULL DEFAULT '{
        "can_view_wellness": true,
        "can_manage_health": false,
        "can_manage_schedules": false,
        "can_manage_contacts": false,
        "can_receive_emergency": true
    }'::jsonb,
    invited_by_user_id      UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    responded_at            TIMESTAMPTZ,
    revoked_at              TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_no_self_care_relationship CHECK (caretaker_user_id IS NULL OR elder_user_id <> caretaker_user_id)
);

CREATE TRIGGER trg_care_relationships_updated_at
    BEFORE UPDATE ON care_relationships FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_care_rel_active_or_pending
    ON care_relationships (elder_user_id, caretaker_user_id)
    WHERE caretaker_user_id IS NOT NULL AND status IN ('pending', 'active');

CREATE UNIQUE INDEX uq_care_rel_primary_caretaker
    ON care_relationships (elder_user_id)
    WHERE role = 'primary_caretaker' AND status = 'active';

CREATE INDEX idx_care_rel_caretaker
    ON care_relationships (caretaker_user_id, status)
    WHERE caretaker_user_id IS NOT NULL;

CREATE TABLE care_contacts (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    linked_user_id          UUID REFERENCES users(id) ON DELETE SET NULL,
    name                    VARCHAR(120) NOT NULL,
    relationship            VARCHAR(64) NOT NULL,
    phone_e164              VARCHAR(20) NOT NULL,
    priority                SMALLINT NOT NULL CHECK (priority BETWEEN 1 AND 20),
    is_primary              BOOLEAN NOT NULL DEFAULT FALSE,
    is_emergency_contact    BOOLEAN NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_care_contact_phone_e164 CHECK (phone_e164 ~ '^\+[1-9][0-9]{6,14}$')
);

CREATE TRIGGER trg_care_contacts_updated_at
    BEFORE UPDATE ON care_contacts FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_care_contact_primary_per_elder
    ON care_contacts (elder_user_id)
    WHERE is_primary = TRUE;

CREATE UNIQUE INDEX uq_care_contact_priority_per_elder
    ON care_contacts (elder_user_id, priority);

-- -----------------------------------------------------------------------------
-- 6. VOICE COMPANION, CONVERSATIONS & MEMORY
-- -----------------------------------------------------------------------------

CREATE TABLE call_schedules (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    frequency_type          call_frequency_type NOT NULL DEFAULT 'daily',
    preferred_time_local    TIME NOT NULL,
    timezone                VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata',
    days_of_week            SMALLINT[] NOT NULL DEFAULT '{1,2,3,4,5,6,7}', -- ISO 1=Mon..7=Sun
    quiet_hours_start       TIME NOT NULL DEFAULT '21:00',
    quiet_hours_end         TIME NOT NULL DEFAULT '08:00',
    max_duration_seconds    INTEGER NOT NULL DEFAULT 600 CHECK (max_duration_seconds BETWEEN 60 AND 1800),
    retry_policy_json       JSONB NOT NULL DEFAULT '{"max_retries": 2, "backoff_minutes": [30, 90], "respect_quiet_hours": true}'::jsonb,
    is_active               BOOLEAN NOT NULL DEFAULT TRUE,
    next_run_at             TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_call_schedules_updated_at
    BEFORE UPDATE ON call_schedules FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_call_schedules_due
    ON call_schedules (next_run_at)
    WHERE is_active = TRUE AND next_run_at IS NOT NULL;

CREATE TABLE voice_calls (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    schedule_id         UUID REFERENCES call_schedules(id) ON DELETE SET NULL,
    scheduled_at        TIMESTAMPTZ NOT NULL,
    initiated_at        TIMESTAMPTZ,
    answered_at         TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    call_type           call_type NOT NULL DEFAULT 'scheduled_checkin',
    language            VARCHAR(16) NOT NULL,
    provider            VARCHAR(40),
    provider_call_id    VARCHAR(128),
    idempotency_key     VARCHAR(160) NOT NULL UNIQUE,
    status              call_status NOT NULL DEFAULT 'scheduled',
    duration_seconds    INTEGER CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
    outcome             call_outcome,
    failure_reason      TEXT,
    retry_count         SMALLINT NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    cost_micros         BIGINT NOT NULL DEFAULT 0 CHECK (cost_micros >= 0),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_voice_calls_updated_at
    BEFORE UPDATE ON voice_calls FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_voice_calls_provider_call_id
    ON voice_calls (provider, provider_call_id)
    WHERE provider IS NOT NULL AND provider_call_id IS NOT NULL;

CREATE INDEX idx_voice_calls_elder_recent
    ON voice_calls (elder_user_id, scheduled_at DESC);

CREATE TABLE voice_call_events (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    voice_call_id   UUID NOT NULL REFERENCES voice_calls(id) ON DELETE CASCADE,
    from_status     call_status,
    to_status       call_status NOT NULL,
    event_source    VARCHAR(64) NOT NULL, -- scheduler, worker, webhook, voice_gateway, api
    payload_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_voice_call_events_call ON voice_call_events (voice_call_id, created_at ASC);

CREATE TABLE conversations (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    voice_call_id           UUID UNIQUE REFERENCES voice_calls(id) ON DELETE SET NULL,
    started_at              TIMESTAMPTZ NOT NULL,
    ended_at                TIMESTAMPTZ,
    language                VARCHAR(16) NOT NULL,
    summary                 TEXT,
    transcript_encrypted    BYTEA, -- Encrypted at application layer; NULL unless transcript_retention granted
    structured_outcome_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    consent_snapshot_json   JSONB NOT NULL DEFAULT '{}'::jsonb,
    retention_expires_at    TIMESTAMPTZ,
    deleted_at              TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_conversations_elder_recent
    ON conversations (elder_user_id, started_at DESC)
    WHERE deleted_at IS NULL;

CREATE TABLE user_memories (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source_conversation_id  UUID REFERENCES conversations(id) ON DELETE SET NULL,
    memory_type             memory_type NOT NULL,
    memory_content          TEXT NOT NULL,
    source                  VARCHAR(32) NOT NULL DEFAULT 'ai_extracted', -- ai_extracted, user_stated, profile
    confidence              NUMERIC(3,2) NOT NULL DEFAULT 0.80 CHECK (confidence BETWEEN 0.00 AND 1.00),
    consent_status          BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at              TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_user_memories_updated_at
    BEFORE UPDATE ON user_memories FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_user_memories_active
    ON user_memories (elder_user_id, memory_type, updated_at DESC)
    WHERE consent_status = TRUE;

-- -----------------------------------------------------------------------------
-- 7. WELLNESS & DAILY ROUTINES
-- -----------------------------------------------------------------------------

CREATE TABLE wellness_checkins (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    checkin_date        DATE NOT NULL,
    mood                SMALLINT CHECK (mood BETWEEN 1 AND 5),
    energy              SMALLINT CHECK (energy BETWEEN 1 AND 5),
    stress              SMALLINT CHECK (stress BETWEEN 1 AND 5),
    sleep_quality       SMALLINT CHECK (sleep_quality BETWEEN 1 AND 5),
    social_connection   SMALLINT CHECK (social_connection BETWEEN 1 AND 5),
    note                TEXT,
    source              checkin_source NOT NULL DEFAULT 'mobile_app',
    client_mutation_id  UUID,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (elder_user_id, checkin_date)
);

CREATE TRIGGER trg_wellness_checkins_updated_at
    BEFORE UPDATE ON wellness_checkins FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE routines (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title                   VARCHAR(120) NOT NULL,
    category                routine_category NOT NULL DEFAULT 'other',
    preferred_time_local    TIME,
    frequency               VARCHAR(32) NOT NULL DEFAULT 'daily',
    is_active               BOOLEAN NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_routines_updated_at
    BEFORE UPDATE ON routines FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_routines_elder_active ON routines (elder_user_id) WHERE is_active = TRUE;

CREATE TABLE routine_completions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    routine_id          UUID NOT NULL REFERENCES routines(id) ON DELETE CASCADE,
    elder_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    completion_date     DATE NOT NULL,
    status              routine_completion_status NOT NULL DEFAULT 'completed',
    note                TEXT,
    client_mutation_id  UUID,
    recorded_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (routine_id, completion_date)
);

CREATE INDEX idx_routine_completions_elder_date
    ON routine_completions (elder_user_id, completion_date DESC);

-- -----------------------------------------------------------------------------
-- 8. PREVENTIVE HEALTHCARE
-- -----------------------------------------------------------------------------

CREATE TABLE health_profiles (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    medical_conditions_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    allergies_json          JSONB NOT NULL DEFAULT '[]'::jsonb,
    medications_json        JSONB NOT NULL DEFAULT '[]'::jsonb,
    preferred_doctor_json   JSONB NOT NULL DEFAULT '{}'::jsonb,
    preferred_hospital_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    notes                   TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_health_profiles_updated_at
    BEFORE UPDATE ON health_profiles FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE health_appointments (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    provider_name           VARCHAR(160) NOT NULL,
    specialty               VARCHAR(100),
    location                TEXT,
    appointment_type        VARCHAR(64) NOT NULL DEFAULT 'consultation',
    scheduled_at            TIMESTAMPTZ NOT NULL,
    follow_up_at            TIMESTAMPTZ,
    status                  appointment_status NOT NULL DEFAULT 'scheduled',
    reminder_config_json    JSONB NOT NULL DEFAULT '{"notify_minutes_before": [1440, 120]}'::jsonb,
    notes                   TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_health_appointments_updated_at
    BEFORE UPDATE ON health_appointments FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_health_appointments_upcoming
    ON health_appointments (elder_user_id, scheduled_at)
    WHERE status IN ('scheduled', 'rescheduled');

CREATE TABLE health_reminders (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    appointment_id      UUID REFERENCES health_appointments(id) ON DELETE SET NULL,
    reminder_type       reminder_type NOT NULL,
    title               VARCHAR(160) NOT NULL,
    description         TEXT,
    scheduled_at        TIMESTAMPTZ NOT NULL,
    frequency           VARCHAR(40) NOT NULL DEFAULT 'once', -- once, daily, weekly, monthly, yearly
    source              reminder_source NOT NULL DEFAULT 'user',
    status              reminder_status NOT NULL DEFAULT 'active',
    last_completed_at   TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_health_reminders_updated_at
    BEFORE UPDATE ON health_reminders FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_health_reminders_due
    ON health_reminders (scheduled_at)
    WHERE status = 'active';

-- -----------------------------------------------------------------------------
-- 9. FAMILY ENGAGEMENT
-- -----------------------------------------------------------------------------

CREATE TABLE family_engagements (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id       UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    caretaker_user_id   UUID REFERENCES users(id) ON DELETE SET NULL,
    engagement_type     engagement_type NOT NULL DEFAULT 'call',
    title               VARCHAR(160) NOT NULL,
    scheduled_at        TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    status              engagement_status NOT NULL DEFAULT 'suggested',
    source              engagement_source NOT NULL DEFAULT 'schedule',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_family_engagements_updated_at
    BEFORE UPDATE ON family_engagements FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_family_engagements_elder
    ON family_engagements (elder_user_id, status, scheduled_at);

-- -----------------------------------------------------------------------------
-- 10. NOTIFICATIONS & PREFERENCES
-- -----------------------------------------------------------------------------

CREATE TABLE notification_preferences (
    user_id                 UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    push_enabled            BOOLEAN NOT NULL DEFAULT TRUE,
    sms_enabled             BOOLEAN NOT NULL DEFAULT TRUE,
    quiet_hours_start       TIME NOT NULL DEFAULT '22:00',
    quiet_hours_end         TIME NOT NULL DEFAULT '07:00',
    max_daily_non_emergency SMALLINT NOT NULL DEFAULT 5 CHECK (max_daily_non_emergency BETWEEN 0 AND 50),
    preferences_json        JSONB NOT NULL DEFAULT '{}'::jsonb,
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_notification_preferences_updated_at
    BEFORE UPDATE ON notification_preferences FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE notifications (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    elder_user_id       UUID REFERENCES users(id) ON DELETE CASCADE,
    notification_type   VARCHAR(64) NOT NULL,
    channel             notification_channel NOT NULL,
    title               VARCHAR(160) NOT NULL,
    body                TEXT NOT NULL,
    payload_json        JSONB NOT NULL DEFAULT '{}'::jsonb,
    scheduled_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    sent_at             TIMESTAMPTZ,
    acknowledged_at     TIMESTAMPTZ,
    delivery_status     notification_status NOT NULL DEFAULT 'pending',
    provider_message_id VARCHAR(128),
    retry_count         SMALLINT NOT NULL DEFAULT 0,
    idempotency_key     VARCHAR(160) UNIQUE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_notifications_updated_at
    BEFORE UPDATE ON notifications FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_notifications_user_recent
    ON notifications (user_id, created_at DESC);

-- -----------------------------------------------------------------------------
-- 11. EMERGENCY ASSISTANCE
-- -----------------------------------------------------------------------------

CREATE TABLE emergency_events (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    elder_user_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    triggered_by_user_id    UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    trigger_type            emergency_trigger_type NOT NULL,
    location_json           JSONB, -- NULL unless emergency_location_sharing consent granted
    status                  emergency_status NOT NULL DEFAULT 'triggered',
    idempotency_key         VARCHAR(160) NOT NULL UNIQUE,
    acknowledged_by_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    acknowledged_at         TIMESTAMPTZ,
    resolved_by_user_id     UUID REFERENCES users(id) ON DELETE SET NULL,
    resolved_at             TIMESTAMPTZ,
    resolution_note         TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_emergency_events_updated_at
    BEFORE UPDATE ON emergency_events FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_emergency_events_elder_open
    ON emergency_events (elder_user_id, created_at DESC);

CREATE TABLE emergency_dispatches (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    emergency_event_id  UUID NOT NULL REFERENCES emergency_events(id) ON DELETE CASCADE,
    care_contact_id     UUID REFERENCES care_contacts(id) ON DELETE SET NULL,
    caretaker_user_id   UUID REFERENCES users(id) ON DELETE SET NULL,
    channel             notification_channel NOT NULL,
    recipient_address   VARCHAR(64) NOT NULL,
    escalation_tier     SMALLINT NOT NULL CHECK (escalation_tier IN (1, 2)),
    delivery_status     notification_status NOT NULL DEFAULT 'pending',
    provider_ref        VARCHAR(128),
    sent_at             TIMESTAMPTZ,
    acknowledged_at     TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_emergency_dispatches_event
    ON emergency_dispatches (emergency_event_id, escalation_tier);

-- -----------------------------------------------------------------------------
-- 12. SUBSCRIPTIONS, OUTBOX, IDEMPOTENCY & AUDIT LOGS
-- -----------------------------------------------------------------------------

CREATE TABLE subscriptions (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    plan                        subscription_plan NOT NULL DEFAULT 'pilot_free',
    status                      subscription_status NOT NULL DEFAULT 'active',
    provider                    VARCHAR(40) NOT NULL DEFAULT 'internal_pilot',
    provider_subscription_id    VARCHAR(128),
    entitlements_json           JSONB NOT NULL DEFAULT '{
        "max_daily_calls": 2,
        "max_caretakers": 5,
        "voice_minutes_monthly": 300
    }'::jsonb,
    expires_at                  TIMESTAMPTZ,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_subscriptions_updated_at
    BEFORE UPDATE ON subscriptions FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX idx_subscriptions_user_active
    ON subscriptions (user_id, status);

CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_type  VARCHAR(64) NOT NULL,
    aggregate_id    UUID NOT NULL,
    event_type      VARCHAR(80) NOT NULL,
    payload_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    status          outbox_status NOT NULL DEFAULT 'pending',
    attempts        SMALLINT NOT NULL DEFAULT 0,
    available_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    dispatched_at   TIMESTAMPTZ,
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_outbox_pending
    ON outbox_events (available_at, created_at)
    WHERE status = 'pending';

CREATE TABLE idempotency_records (
    idempotency_key     VARCHAR(160) NOT NULL,
    scope               VARCHAR(80) NOT NULL,
    user_id             UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    request_hash        CHAR(64) NOT NULL,
    response_status     SMALLINT NOT NULL,
    response_body_json  JSONB NOT NULL,
    expires_at          TIMESTAMPTZ NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (scope, user_id, idempotency_key)
);

CREATE INDEX idx_idempotency_expires ON idempotency_records (expires_at);

CREATE TABLE audit_logs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_user_id   UUID REFERENCES users(id) ON DELETE SET NULL,
    elder_user_id   UUID REFERENCES users(id) ON DELETE SET NULL,
    action          VARCHAR(80) NOT NULL,
    resource_type   VARCHAR(64) NOT NULL,
    resource_id     UUID,
    details_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    ip_address      INET,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_logs_elder ON audit_logs (elder_user_id, created_at DESC);
CREATE INDEX idx_audit_logs_actor ON audit_logs (actor_user_id, created_at DESC);

COMMIT;
