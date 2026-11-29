# SAATHI (साथी)
# LOW-LEVEL DESIGN (LLD)

**Product:** Saathi – Elderly Care, Companionship & Family Connection Platform  
**Document Version:** 1.0  
**Companion Documents:** [product-vision.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-vision.md), [product-hld.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-hld.md), [database-schema.sql](file:///Users/anshumanpandey/antigravity-projects/Sathi/database-schema.sql), [api-contracts.yaml](file:///Users/anshumanpandey/antigravity-projects/Sathi/api-contracts.yaml)

---

## 1. Purpose & Scope

This Low-Level Design translates the Saathi HLD into concrete module interfaces, runtime process boundaries, state transitions, concurrency/idempotency guarantees, authorization rules, voice media streaming mechanics, and offline synchronization protocols ready for Phase 1–6 implementation.

---

## 2. Runtime Process Topology

Although the backend codebase is a single Python/FastAPI **modular monolith**, production deploys **four distinct process roles** from the same container image so real-time voice streaming, scheduled polling, batch jobs, and REST APIs do not contend for resources:

| Process Role | Entrypoint | Scaling Axis | Responsibilities |
|---|---|---|---|
| `api-server` | `uvicorn app.main:app` | Stateless HTTP replicas | REST `/api/v1` endpoints, JWT auth, RBAC & consent checks, telephony webhooks, transactional outbox writes |
| `outbox-scheduler` | `python -m app.workers.scheduler` | Singleton (leader lock via Redis) | Polls `outbox_events`, `call_schedules.next_run_at`, `health_reminders.scheduled_at`, `health_appointments`, and enqueues ARQ jobs |
| `job-worker` | `arq app.workers.worker.WorkerSettings` | Horizontal worker pods | Outbound call initiation, call retries, conversation post-processing, memory extraction, FCM/SMS delivery, emergency escalation |
| `voice-gateway` | `uvicorn app.voice_gateway:app` | Sticky/long-lived WebSocket pods | Low-latency bidirectional audio streaming (`TelephonyProvider` WebSocket/RTP ↔ Streaming STT ↔ LLM ↔ Streaming TTS) |

### Why `voice-gateway` is Separate from `job-worker`
- Redis task workers (`arq`) are optimized for finite jobs with timeouts and retries.
- Live voice calls hold persistent WebSocket/RTP connections for 2–10 minutes with strict turn-taking latency targets (`< 800 ms` mouth-to-ear).
- Separating `voice-gateway` allows `job-worker` restarts/deploys without dropping active calls and lets voice pods scale on concurrent active call count rather than queue depth.

---

## 3. Modular Monolith Package Layout & Dependency Rules

```text
backend/app/
├── core/                  # Config, structured logging, security, error types, idempotency, DB session
├── modules/
│   ├── identity/          # Auth, JWT + refresh-token rotation, device registration
│   ├── users/             # User profiles, preferences, account deletion
│   ├── consent/           # Consent matrix, versioning, audit trail
│   ├── care_network/      # Caretaker invitations, CareRelationship RBAC, CareContact CRUD
│   ├── voice_companion/   # CallSchedule, VoiceCall state machine, Telephony webhook ingestion
│   ├── conversation/      # Real-time orchestrator, context builder, summary/memory extractor
│   ├── wellness/          # WellnessCheckin, rule-based trends/insights
│   ├── routines/          # Routine & RoutineCompletion
│   ├── health_management/ # HealthProfile, HealthAppointment, HealthReminder
│   ├── family_engagement/ # FamilyEngagement reminders & confirmation workflow
│   ├── emergency/         # Deterministic SOS state machine & multi-tier escalation
│   ├── notifications/     # Channel router (Push/SMS/Voice/In-app), rate limiting, quiet hours
│   └── subscriptions/     # Entitlements & store receipt verification
├── infrastructure/
│   ├── database/          # SQLAlchemy 2.x async engine, models, BaseRepository, OutboxRepository
│   ├── queue/             # ARQ/Redis pool, job enqueue helpers, distributed lock
│   ├── telephony/         # TelephonyProvider ABC + Exotel/Twilio/Plivo adapters
│   ├── speech/            # SpeechToTextProvider & TextToSpeechProvider ABCs + adapters
│   ├── ai/                # LLMProvider ABC + structured-output adapters + prompt registry
│   ├── push/              # FCM adapter
│   └── sms/               # SMS adapter
├── workers/               # Scheduler & ARQ job handlers
└── voice_gateway/         # FastAPI WebSocket server for live call media streams
```

### Module Boundary Rules
1. Modules **never** import another module's SQLAlchemy ORM models directly for writes; cross-module mutations happen through exported **Service interfaces** or **Outbox Domain Events**.
2. Every service method accepts `(db: AsyncSession, actor: ActorContext, ...)` and enforces authorization before reading or mutating elder-scoped data.
3. All external provider SDKs live strictly inside `infrastructure/` behind Python `Protocol` / `ABC` interfaces.

---

## 4. Authentication, Authorization & Consent Enforcement

### 4.1 Token & Session Lifecycle (`identity`)
- **Access Token:** Short-lived JWT (`15 minutes`, RS256/ES256 or HS256 in dev) containing `sub` (`user_id`), `account_type`, `session_id`, `jti`.
- **Refresh Token:** Opaque 256-bit random token stored as `SHA-256` hash in `refresh_tokens` (`30 days` TTL), bound to `device_id`.
- **Rotation & Reuse Detection:** Every `POST /auth/refresh` atomically marks the presented token as revoked and issues a new token pair. If a previously revoked refresh token is replayed, all active refresh tokens for that `session/device` (or user) are revoked and `401 TOKEN_REUSE_DETECTED` is returned.

### 4.2 Elder-Scoped Authorization Matrix (`core/permissions.py`)
Every `/elders/{elder_id}/...` route resolves an `AccessPolicy` dependency:

| Resource / Action | Elder (`actor.id == elder_id`) | `primary_caretaker` | `secondary_caretaker` | `family_member` |
|---|---|---|---|---|
| Profile (`GET`/`PATCH`) | Read / Write | Read (Write if `can_edit_profile`) | Read | Read basic |
| Consents (`GET`/`PUT`) | Read / Write | Read-only (cannot grant/revoke elder consent) | Denied | Denied |
| Care Network & Contacts | Full CRUD | Invite/Read if `can_manage_contacts` | Read | Read |
| Call Schedules (`POST`/`PATCH`/`DELETE`) | Full CRUD | Allowed if `can_manage_schedules` | Read | Denied |
| Conversations & Memories (`GET`/`DELETE`) | Full Read / Delete | **Denied by default**; summary only if `family_wellness_sharing` consent AND `can_view_wellness` | Denied | Denied |
| Raw Transcripts / Audio | Read / Delete | **Always Denied** (private to elder) | **Always Denied** | **Always Denied** |
| Wellness Check-ins & Insights | Full Read / Write | Read if `family_wellness_sharing` consent AND `can_view_wellness` | Read if consented | Read if consented |
| Routines (`GET`/`POST`/`complete`) | Full CRUD | Read / Write if `can_manage_health` | Read | Read |
| Health Profile, Appointments, Reminders | Full CRUD | Read / Write if `health_data_sharing` consent AND `can_manage_health` | Read if consented | Read if consented |
| Family Engagement | Read / Request | Read / Complete / Reschedule | Read / Complete | Read / Complete |
| Emergency Trigger (`POST`) | Allowed | Allowed (if assisting) | Allowed | Allowed |
| Emergency Ack / Resolve (`POST`) | Allowed | Allowed | Allowed | Allowed if responder |

### 4.3 Consent Gate (`consent` module)
Before any sensitive operation executes (API or background worker), `ConsentService.is_granted(elder_id, consent_type)` is checked:
- `ai_voice_calls`: Checked by `outbox-scheduler` and `job-worker` right before dialing. If revoked, call transitions to `cancelled` without dialing.
- `transcript_retention`: Checked by `conversation_processing` worker. If false, transcript text is discarded in memory after summary extraction; only structured wellness signals (if permitted) are stored.
- `raw_audio_recording`: Off (`false`) by default; telephony provider recording flag is only enabled when explicitly `true`.
- `family_wellness_sharing`: Checked before surfacing wellness summaries/trends to caretakers or sending wellness-derived family nudges.
- `emergency_location_sharing`: Checked when `POST /emergency/trigger` attaches GPS coordinates; if `false`, location is stripped before persisting `emergency_events.location_json` and dispatching alerts.

---

## 5. Transactional Outbox & Reliable Job Processing

### 5.1 Outbox Pattern
To prevent lost events when committing DB changes and pushing to Redis:
1. Domain service updates business tables and inserts a row into `outbox_events` (`status = 'pending'`) inside the **same PostgreSQL transaction**.
2. `outbox-scheduler` polls `SELECT ... FROM outbox_events WHERE status = 'pending' AND available_at <= now() ORDER BY created_at LIMIT 100 FOR UPDATE SKIP LOCKED`.
3. For each event, it enqueues the corresponding ARQ job using `job_id = f"outbox:{event.id}"` (Redis-level deduplication) and updates `outbox_events.status = 'dispatched'`.
4. Failed dispatches increment `attempts` with exponential backoff (`available_at = now() + 2^attempts * 5s`); after 10 attempts, `status = 'failed'` and an operational alert fires.

### 5.2 Idempotency Guarantees
- **API Mutations:** Critical endpoints (`POST /voice/calls/trigger`, `POST /emergency/trigger`, `POST /wellness/checkins`, `POST /routines/{id}/complete`, `POST /health/reminders/{id}/complete`) accept `Idempotency-Key` header (or `client_mutation_id` for offline sync). Records are stored in `idempotency_records` keyed by `(scope, user_id, idempotency_key)` with a SHA-256 `request_hash`. Replays with matching hash return the original stored response; mismatched hash returns `409 IDEMPOTENCY_CONFLICT`.
- **Scheduled Voice Calls:** `voice_calls.idempotency_key` uses `f"sched:{schedule_id}:{scheduled_at_utc.isoformat()}"` with a `UNIQUE` constraint so scheduler restarts or double polls can never create duplicate call rows.
- **Telephony Webhooks:** Webhooks carry `provider` + `provider_call_id` + provider event ID. State transitions use optimistic locking / `SELECT ... FOR UPDATE` and verify legal state-machine edges.

---

## 6. Voice Companion & Live Media Pipeline

### 6.1 Outbound Call State Machine (`voice_companion`)
Allowed transitions enforced in `VoiceCallStateMachine.transition(call, target_status)`:

```text
scheduled ──────────► queued ──────────► initiating ──────────► ringing
    │                    │                    │                    │
    ▼                    ▼                    ▼                    ├──► answered ──► in_conversation
cancelled            cancelled             failed              no_answer                │
                                              │                    │                    ├──► completed ──► processed
                                              │                    ▼                    ├──► escalation_required ──► processed
                                              └──────────► retry_scheduled ◄────────────┴──► failed
                                                                  │
                                                         (max retries exceeded)
                                                                  ▼
                                                           terminal_failure
```
Every transition inserts an immutable row into `voice_call_events` (`from_status`, `to_status`, `event_source`, `payload_json`).

### 6.2 Real-Time Voice Turn Loop (`voice-gateway`)
1. When `TelephonyProvider` answers and opens a WebSocket media stream (`/internal/voice/stream/{voice_call_id}?token=<signed_ephemeral_jwt>`):
2. **Session Init (`< 150 ms`):** Load `CallContextBundle` cached in Redis by `job-worker` before dialing:
   - `preferred_language`, `display_name`, `max_duration_seconds` (default `600s` = 10 min cost cap).
   - Compact `UserProfileMemory` + last 2 `ConversationSummaryMemory` + active `ActionMemory` + today's `HealthReminder` titles (strictly capped at `<= 1,500` tokens).
   - Safety & persona system prompt (non-diagnostic, respectful, native-language warm tone).
3. **Streaming Turn Pipeline:**
   - **VAD + Streaming STT:** Incoming PCM/mulaw frames go through Voice Activity Detection (`silence_threshold_ms = 700 ms`, barge-in enabled) and `SpeechToTextProvider.stream()`.
   - **LLM + Tool Guardrails:** Finalized user utterance triggers `LLMProvider.stream_chat()`. Only three **read/intent** tools are exposed to the LLM during a call:
     - `propose_reminder_followup(title, suggested_time)` → queued as pending suggestion; confirmed verbally, validated by backend.
     - `request_family_callback(reason)` → writes action item; processed post-call.
     - `flag_urgent_help_request(utterance_excerpt)` → immediately emits `EscalationRequired` to backend Emergency module **without** waiting for call end.
   - **Streaming TTS:** Sentence chunks from LLM stream directly to `TextToSpeechProvider.synthesize_stream()` and back over the telephony WebSocket. If the user speaks during playback (barge-in), TTS playback buffer flushes immediately.
4. **Call End & Post-Processing (`conversation_processing` ARQ job):**
   - Triggered on `completed` or `escalation_required` webhook.
   - Runs structured extraction (JSON schema validated via Pydantic) to produce:
     - `summary` (2–4 sentences, elder's language + English summary metadata if needed for insights).
     - `structured_outcome`: `{ mood_signal, energy_signal, sleep_signal, loneliness_signal, reported_concerns[], requested_family_callback }`.
     - Candidate `USER_MEMORY` updates (max 3 per call, deduplicated, respecting consent).
   - If `transcript_retention` consent is `false`, transcript is wiped immediately after extraction.
   - Writes `WELLNESS_CHECKIN` observation (tagged `source = 'voice_call'`) only if no manual check-in exists for today, or attaches structured signal without overwriting user-entered values.

### 6.3 Quiet Hours & Retry Policy (`call_schedules`)
- Default `retry_policy_json`: `{"max_retries": 2, "backoff_minutes": [30, 90], "respect_quiet_hours": true}`.
- Before scheduling a retry, `CallSchedulerService` converts candidate retry timestamp into `call_schedules.timezone`. If it falls inside `[quiet_hours_start, quiet_hours_end]` (e.g., `21:00–08:00`), the retry is pushed to the next day's `preferred_time_local` (or skipped as `terminal_failure` if daily call already overlaps).

---

## 7. Deterministic Emergency Escalation (`emergency`)

Emergency workflows **never** wait on an LLM decision:
1. Trigger enters via `POST /elders/{elder_id}/emergency/trigger` or `flag_urgent_help_request` tool call.
2. `EmergencyService.trigger()` checks `idempotency_key` (or active open emergency within last `5 minutes` for the same elder to avoid duplicate storms).
3. Creates `EMERGENCY_EVENT` (`status = 'triggered'`) and inserts `outbox_events` (`EmergencyTriggered`).
4. **Tier 1 Dispatch (Immediate, `< 5s`):**
   - Queries `CARE_CONTACT` (`is_emergency_contact = true`, ordered by `is_primary DESC, priority ASC`) and linked `CARE_RELATIONSHIP` users.
   - Dispatches **Push (high-priority FCM) + SMS + Automated Voice Alert** (where configured) to Tier 1 (Primary Contact).
   - Creates `EMERGENCY_DISPATCH` rows for full auditability.
5. **Escalation Timer (`emergency_escalation` delayed ARQ job, `+120 seconds`):**
   - If `EMERGENCY_EVENT.status` is still not `'acknowledged'` or `'resolved'`, transitions to `'escalated_secondary'` and dispatches to Tier 2 (Secondary Contacts).
   - Simultaneously sends push/in-app prompt to the Elder app displaying local emergency helpline numbers (`112` / regional equivalents) and primary hospital from `HEALTH_PROFILE`.
6. **Acknowledgment & Resolution:**
   - Any authorized contact calling `POST .../acknowledge` sets `status = 'acknowledged'`, cancels pending escalation timers, and notifies other notified contacts so the family knows someone has responded.

---

## 8. Wellness Intelligence & Family Engagement (`wellness`, `family_engagement`)

- **Rule-Based Signal Engine (runs nightly & post-call):**
  - Evaluates sliding 7-day window of `WELLNESS_CHECKIN` + `CONVERSATION.structured_outcome_json`.
  - Example rules:
    - `loneliness_count_7d >= 3` OR `low_mood_streak >= 3` → creates non-alarmist `WELLNESS_INSIGHT` for elder (suggesting favorite hobby or calling family) and, **only if `family_wellness_sharing` is granted**, creates a gentle `FAMILY_ENGAGEMENT` call nudge.
    - `elder_requested_callback == true` → immediately creates `FAMILY_ENGAGEMENT` (`source = 'elder_request'`) and notifies the requested caretaker (no private transcript details shared).
- **Rate Limiting (`notifications`):**
  - Non-emergency family engagement notifications are capped (`max_daily_non_emergency = 2` default) and respect the **caretaker's** local `quiet_hours` in `notification_preferences`.

---

## 9. Android Client Architecture & Offline Sync (`Elder` & `Family` modes)

### 9.1 Package Structure (Kotlin + Jetpack Compose)
```text
android/app/src/main/java/com/saathi/app/
├── core/
│   ├── network/       # Retrofit, OkHttp AuthInterceptor + TokenAuthenticator (single-flight refresh)
│   ├── database/      # Room DB, DAOs, SyncPendingMutation entity
│   ├── datastore/     # Encrypted DataStore (tokens, active role, active elderId, theme/font scale)
│   └── sync/          # WorkManager SyncWorker
├── feature/
│   ├── auth/          # Login, OTP/Register, Role & Elder selector
│   ├── elder_home/    # Voice-first home, big "Call Saathi" & "SOS" buttons, today's reminders
│   ├── wellness/      # 1-tap mood/energy check-in + routine check-off
│   ├── health/        # Medications/appointments/reminders calendar
│   ├── family_home/   # Caretaker dashboard, wellness summary, call nudges, shared tasks
│   ├── emergency/     # SOS confirmation/countdown (3s cancelable), live ack status, offline fallback
│   └── settings/      # Language, quiet hours, granular consent toggles
└── ui/theme/          # Material 3 elder-accessible tokens (min 48dp touch targets, >= 18sp body)
```

### 9.2 Offline Room Sync Protocol
- **Write-Through Local Cache:** Offline-supported actions (`wellness_checkin`, `routine_completion`, `health_reminder_complete`) write immediately to Room with `sync_status = 'PENDING'` and enqueue a `sync_mutation` row containing a client-generated `UUIDv4` (`client_mutation_id` used as `Idempotency-Key`).
- **Background Sync (`WorkManager`):** Runs with `NetworkType.CONNECTED` constraint and exponential backoff. Replays mutations FIFO to `/api/v1/elders/{elder_id}/...`.
- **Conflict Resolution:**
  - `WELLNESS_CHECKIN` (unique per `elder_id + checkin_date`): Last-Write-Wins based on `client_updated_at`, returning server-merged state.
  - `ROUTINE_COMPLETION` / `HEALTH_REMINDER`: Idempotent on `client_mutation_id` + completion date.
- **Offline Emergency Safety:** If `NetworkMonitor.isOnline == false` when the elder triggers SOS, the Android app immediately surfaces a high-contrast fallback screen offering **one-tap native cellular dial (`ACTION_CALL` / `ACTION_DIAL`)** to the locally cached `CARE_CONTACT` primary phone number and local emergency services (`112`), clearly stating internet delivery could not be confirmed.

---

## 10. Error Handling & API Conventions

All error responses follow a uniform RFC-style JSON envelope:

```json
{
  "error": {
    "code": "CONSENT_REQUIRED",
    "message": "Elder has not granted consent for family_wellness_sharing.",
    "request_id": "req_01J...",
    "details": {
      "consent_type": "family_wellness_sharing"
    }
  }
}
```

| HTTP Status | Standard Error Codes |
|---|---|
| `400` | `VALIDATION_ERROR`, `INVALID_STATE_TRANSITION` |
| `401` | `UNAUTHORIZED`, `TOKEN_EXPIRED`, `TOKEN_REUSE_DETECTED` |
| `403` | `FORBIDDEN`, `CONSENT_REQUIRED`, `ENTITLEMENT_REQUIRED` |
| `404` | `RESOURCE_NOT_FOUND` |
| `409` | `CONFLICT`, `IDEMPOTENCY_CONFLICT`, `DUPLICATE_CHECKIN` |
| `422` | `UNPROCESSABLE_ENTITY` |
| `429` | `RATE_LIMIT_EXCEEDED` |
| `502` / `503` | `PROVIDER_UNAVAILABLE` |

Pagination uses cursor-based pagination (`?cursor=<opaque>&limit=20`, max `100`) returning `{ "items": [...], "next_cursor": "..." }`. All timestamps in JSON are ISO-8601 UTC (`Z`), paired with user `timezone` where local wall-clock scheduling applies.
