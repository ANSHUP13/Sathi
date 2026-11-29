# SAATHI (साथी)
# HIGH-LEVEL DESIGN (HLD)

**Product:** Saathi – Elderly Care, Companionship & Family Connection Platform  
**Document Version:** 1.0  
**Status:** Proposed Architecture  
**Architecture Style:** Modular Monolith + Asynchronous Workers + External Voice Services  
**Initial Platform:** Android  
**Backend:** Python / FastAPI  
**Database:** PostgreSQL  

---

# 1. Executive Summary

Saathi is a technology-enabled elderly care platform designed to provide proactive companionship, emotional wellness support, preventive healthcare reminders, emergency assistance, and family connectivity.

The platform will serve two primary user groups:

1. Elderly individuals receiving companionship, wellness support, health reminders, and assistance.
2. Family members and caretakers who want to remain connected and participate in their loved ones' care.

Saathi will proactively initiate scheduled voice calls, conduct natural conversations in the user's preferred language, track wellness patterns, manage reminders, encourage family interaction, and facilitate appropriate follow-up actions.

The system will combine a mobile application, backend services, scheduling and notification infrastructure, AI-powered voice interactions, healthcare reminder workflows, and a caretaker experience.

The architecture will prioritize:

- Reliability of scheduled calls and reminders.
- Low-friction interaction for elderly users.
- Native-language voice conversations.
- Privacy and consent.
- Secure handling of personal and health-related data.
- Reliable event processing.
- Maintainability and cost efficiency.
- Scalability as the number of users and calls increases.

The initial implementation will use a modular monolithic backend with independently scalable asynchronous workers. Microservices will not be introduced during the MVP phase unless a clear technical requirement emerges.

---

# 2. Problem Statement

Existing digital wellness applications primarily rely on users opening applications, entering information, tracking activities, and responding to reminders.

This model is not ideal for elderly users who may:

- Be uncomfortable using smartphones.
- Forget to open applications.
- Have limited familiarity with digital interfaces.
- Prefer speaking over typing.
- Live alone or spend significant time without meaningful interaction.
- Have family members living in other cities or countries.
- Require assistance managing healthcare appointments.
- Need a simple mechanism for contacting family or trusted people.

Family members may care deeply about their elderly parents but may not have a consistent mechanism to understand their well-being or coordinate their care.

Saathi addresses these limitations by shifting from a passive application to a proactive care system.

The platform will initiate interactions, understand the user's needs, maintain relevant context, schedule appropriate follow-ups, and facilitate human involvement when necessary.

---

# 3. System Goals

## 3.1 Functional Goals

The system must support:

- Elder registration and onboarding.
- Elder profiles and preferences.
- Caretaker registration and invitations.
- Trusted care network management.
- Scheduled outbound voice calls.
- Native-language conversational AI.
- Daily emotional and wellness check-ins.
- Conversation context and memory.
- Daily routine management.
- Health reminders and appointments.
- Family call reminders.
- Emergency contact management.
- Emergency assistance workflows.
- Notification delivery.
- Caregiver dashboard.
- Wellness history and insights.
- Consent and data-sharing management.
- Subscription and entitlement management.

## 3.2 Non-Functional Goals

The system must be:

- Reliable.
- Secure.
- Privacy-preserving.
- Accessible.
- Scalable.
- Observable.
- Cost-efficient.
- Resilient to third-party failures.
- Maintainable by a small engineering team.

---

# 4. Non-Goals

The initial platform will not attempt to:

- Diagnose medical conditions.
- Prescribe medications or treatment.
- Replace doctors or professional caregivers.
- Replace emergency services.
- Provide continuous medical monitoring.
- Guarantee emergency response.
- Automatically infer that missed calls mean a medical emergency.
- Build its own telecom network.
- Build its own speech recognition or speech synthesis models.
- Develop proprietary foundation models.
- Implement complex hospital integrations during MVP.
- Build a social media platform.
- Introduce microservices prematurely.

---

# 5. Users and System Actors

## 5.1 Elderly User

The primary user.

Capabilities:

- Receive scheduled calls.
- Speak with Saathi.
- Manage personal preferences.
- View health reminders.
- Maintain a wellness profile.
- Manage trusted contacts.
- Request assistance.
- Review and control information-sharing preferences.

## 5.2 Caretaker / Family Member

A secondary user who may be a son, daughter, spouse, relative, or trusted caregiver.

Capabilities:

- Accept invitations.
- View permitted care information.
- Receive notifications.
- Call the elderly person.
- Manage shared appointments and reminders.
- Coordinate care.
- Receive agreed wellness alerts.
- Help with health-related follow-ups.

## 5.3 Saathi AI

A conversational system responsible for:

- Conducting voice interactions.
- Understanding user input.
- Maintaining conversation context.
- Generating natural responses.
- Asking relevant questions.
- Detecting requests for assistance.
- Producing structured conversation outcomes.
- Triggering permitted follow-up workflows.

AI will not directly execute privileged actions without validation by backend systems.

## 5.4 System Administrator

Responsible for:

- Platform operations.
- User support.
- Configuration management.
- Service monitoring.
- Operational troubleshooting.
- Security and abuse management.

Administrator access to sensitive user data must be restricted, controlled, and auditable.

---

# 6. System Architecture

## 6.1 High-Level Architecture

```mermaid
flowchart TD

    Elder[ Elderly User ]
    Family[ Family / Caretaker ]

    Android[Elder Android App]
    CareApp[Family App / Web Portal]

    Elder --> Android
    Family --> CareApp

    Android --> API
    CareApp --> API

    API[API Layer - FastAPI]

    API --> Auth[Authentication & Authorization]
    API --> User[User & Care Profile]
    API --> Care[Care Network]
    API --> Wellness[Wellness]
    API --> Health[Health & Appointments]
    API --> Habits[Routine & Habits]
    API --> Emergency[Emergency]
    API --> Subscription[Subscription]

    API --> DB[(PostgreSQL)]
    API --> Cache[(Redis)]

    Scheduler[Scheduler]
    Queue[Job Queue]
    Worker[Background Workers]

    Scheduler --> Queue
    Queue --> Worker

    Worker --> Voice[Voice Orchestration]
    Worker --> Notifications[Notification Service]
    Worker --> HealthJobs[Health Reminder Jobs]
    Worker --> FamilyJobs[Family Engagement Jobs]

    Voice --> Telephony[Telephony Provider]
    Voice --> STT[Speech Recognition]
    Voice --> LLM[Conversational AI]
    Voice --> TTS[Speech Synthesis]

    Telephony --> Elder

    Notifications --> FCM[Push Notification Provider]
    Notifications --> SMS[SMS Provider]

    Worker --> DB
    Worker --> Cache

    API --> Observability[Monitoring & Logging]
    Worker --> Observability
    Voice --> Observability
```

The backend will act as the central orchestration layer.

Mobile clients will communicate with the backend through authenticated APIs. Scheduled workflows will be executed asynchronously. Voice calls will be handled through a dedicated voice orchestration module that integrates with external telephony, speech, and AI providers.

---

# 7. Architectural Style

## 7.1 Modular Monolith

The backend will initially be implemented as a modular monolith.

All primary business domains will exist within a single backend deployment but will maintain clearly defined module boundaries.

Advantages:

- Simpler deployment.
- Lower infrastructure cost.
- Easier debugging.
- Faster development.
- Easier transaction management.
- Less distributed-system complexity.
- Suitable for an early-stage product.

The modules will be designed so that they can be extracted into independent services in the future if necessary.

## 7.2 Asynchronous Processing

Operations that do not require an immediate response will be executed asynchronously.

Examples:

- Scheduling voice calls.
- Sending push notifications.
- Sending SMS.
- Generating weekly wellness summaries.
- Processing call transcripts.
- Generating AI insights.
- Health reminder processing.
- Family engagement reminders.
- Retry processing.
- Call outcome analysis.

This prevents slow external integrations from blocking user-facing API requests.

## 7.3 Event-Driven Internal Architecture

The backend will generate internal domain events when meaningful activities occur.

Examples:

- `ElderRegistered`
- `CaregiverInvited`
- `CaregiverAcceptedInvitation`
- `ScheduledCallDue`
- `CallInitiated`
- `CallCompleted`
- `CallFailed`
- `WellnessConcernDetected`
- `AssistanceRequested`
- `HealthAppointmentDue`
- `FamilyCallReminderDue`
- `EmergencyTriggered`

Events will be consumed by relevant background workflows.

For MVP, these events can be implemented using a database-backed job queue and transactional outbox pattern rather than a separate Kafka infrastructure.

---

# 8. Major System Components

## 8.1 Mobile Applications

### Elder Application

The elder application will be designed to be extremely simple.

Primary features:

- Home screen.
- Upcoming call schedule.
- Call Saathi.
- Daily wellness check-in.
- Health reminders.
- Appointment calendar.
- Emergency help.
- Caretaker information.
- Personal preferences.
- Language settings.
- Privacy settings.

The application should support voice interaction wherever possible.

### Family Application / Portal

The family experience will provide:

- Elder profile.
- Care network.
- Wellness summary.
- Upcoming appointments.
- Health reminders.
- Family call reminders.
- Care tasks.
- Notifications.
- Emergency contact details.
- Shared care schedule.
- Multiple elderly family profiles in the future.

For the initial release, the family experience may be delivered through the Android application with role-based views. A web portal may be introduced later if it improves caregiver accessibility.

---

# 9. Backend Architecture

## 9.1 Backend Technology Stack

| Component | Technology |
|---|---|
| Programming language | Python |
| Backend framework | FastAPI |
| API style | REST / JSON |
| Database | PostgreSQL |
| ORM | SQLAlchemy 2.x |
| Database migrations | Alembic |
| Authentication | Managed identity provider or secure token-based auth |
| Cache | Redis |
| Background queue | Redis-backed queue |
| Scheduler | Background scheduler / job scheduler |
| Push notifications | Firebase Cloud Messaging |
| Telephony | External voice provider abstraction |
| Speech recognition | External STT provider |
| Speech synthesis | External TTS provider |
| AI | LLM provider abstraction |
| Object storage | S3-compatible storage when needed |
| Containerization | Docker |
| CI/CD | GitHub Actions |
| Monitoring | Sentry + metrics + structured logs |

## 9.2 Backend Modules

```text
backend/
├── app/
│   ├── main.py
│   ├── core/
│   │   ├── config.py
│   │   ├── security.py
│   │   ├── permissions.py
│   │   ├── logging.py
│   │   └── exceptions.py
│   │
│   ├── api/
│   │   └── v1/
│   │       ├── router.py
│   │       └── endpoints/
│   │
│   ├── modules/
│   │   ├── identity/
│   │   ├── users/
│   │   ├── care_network/
│   │   ├── voice_companion/
│   │   ├── conversation/
│   │   ├── wellness/
│   │   ├── health_management/
│   │   ├── appointments/
│   │   ├── routines/
│   │   ├── family_engagement/
│   │   ├── notifications/
│   │   ├── emergency/
│   │   ├── insights/
│   │   ├── subscriptions/
│   │   └── consent/
│   │
│   ├── infrastructure/
│   │   ├── database/
│   │   ├── queue/
│   │   ├── telephony/
│   │   ├── speech/
│   │   ├── ai/
│   │   ├── push/
│   │   └── storage/
│   │
│   ├── workers/
│   ├── events/
│   ├── schemas/
│   └── services/
│
├── migrations/
├── tests/
├── Dockerfile
└── pyproject.toml
```

---

# 10. Voice Companion Architecture

The voice companion is one of Saathi's most critical systems.

It must reliably schedule, initiate, conduct, and complete conversations with elderly users.

## 10.1 Voice System Components

The voice system consists of:

1. Call Scheduler.
2. Call Orchestrator (Redis job worker for outbound initiation, state transitions, and retries).
3. Real-Time Voice Media Session Runtime (dedicated async WebSocket/media-streaming runtime for live bidirectional audio, separate from batch Redis workers).
4. Telephony Integration.
5. Speech Recognition.
6. Conversation Engine.
7. Context / Memory Retrieval.
8. AI Response Generation.
9. Speech Synthesis.
10. Call State Management.
11. Call Outcome Processor.

### Provider Abstraction

Saathi must avoid direct dependency on a single telephony or AI provider.

Interfaces should be defined for:

- `TelephonyProvider`
- `SpeechToTextProvider`
- `TextToSpeechProvider`
- `LLMProvider`

This allows providers to be replaced as pricing, quality, language coverage, reliability, or regulations change.

## 10.2 Outbound Call Flow

```mermaid
sequenceDiagram
    participant S as Scheduler
    participant Q as Queue
    participant W as Call Worker
    participant B as Backend
    participant T as Telephony Provider
    participant E as Elder
    participant AI as Conversation Engine
    participant DB as PostgreSQL

    S->>Q: Call job becomes due
    Q->>W: Deliver call job
    W->>B: Validate consent, schedule, quiet hours
    B->>DB: Load profile, language, context
    B-->>W: Call configuration
    W->>T: Initiate outbound call
    T->>E: Ring phone
    E->>T: Answer
    T->>AI: Establish live media stream (WebSocket / RTP)
    Note over T,AI: Handled by dedicated low-latency Voice Media Session Runtime
    AI->>AI: Speech recognition
    AI->>AI: Retrieve context
    AI->>AI: Generate response
    AI->>AI: Speech synthesis
    AI->>T: Response audio
    T->>E: Play response
    AI->>AI: Continue conversation
    T->>W: Call completed webhook / event
    W->>DB: Store call result
    W->>Q: Enqueue conversation_processing & follow-ups if required
```

## 10.3 Call Scheduling

Call scheduling must support:

- Preferred call time.
- User timezone.
- Frequency.
- Language.
- Call duration limits.
- Quiet hours.
- Retry policy.
- User opt-out.
- Call history.
- Provider availability.

Call schedule examples:

- Daily at 10:00 AM.
- Monday, Wednesday, Friday at 11:00 AM.
- Two calls per day.
- Weekly family reflection.
- Health follow-up call after an appointment.

Call schedules should be stored in the database rather than existing only in worker memory.

## 10.4 Call State Machine

Each outbound call will maintain a state.

```mermaid
stateDiagram-v2
    Scheduled --> Queued
    Queued --> Initiating
    Initiating --> Ringing
    Ringing --> Answered
    Ringing --> NoAnswer
    Ringing --> Failed
    Answered --> InConversation
    InConversation --> Completed
    InConversation --> EscalationRequired
    InConversation --> Failed
    NoAnswer --> RetryScheduled
    RetryScheduled --> Queued
    Failed --> RetryScheduled
    Failed --> TerminalFailure
    Completed --> Processed
```

All state transitions must be recorded.

The system must prevent duplicate calls caused by queue retries, provider webhooks, or worker restarts.

## 10.5 Conversation Engine

The conversation engine will be responsible for generating context-aware conversations.

Conversation inputs:

- User profile.
- Preferred language.
- Call purpose.
- Previous conversation summary.
- Recent wellness check-ins.
- Recent concerns.
- User preferences.
- Relevant routines.
- Consent rules.
- Safety instructions.

Conversation outputs:

- Response text.
- Audio response.
- Conversation state.
- Structured wellness observations.
- Follow-up action suggestions.
- Escalation signals.
- Call outcome.

The AI will not be allowed to independently access unrestricted databases or perform arbitrary actions.

It will operate through controlled tools and validated backend interfaces.

---

# 11. AI Conversation Pipeline

## 11.1 Voice Interaction

The proposed pipeline:

```mermaid
flowchart LR
    A[User Speech] --> B[Telephony Audio]
    B --> C[Speech Recognition]
    C --> D[Conversation Orchestrator]
    D --> E[Context Retrieval]
    E --> F[LLM]
    F --> G[Response Validation]
    G --> H[Speech Synthesis]
    H --> I[Audio Response]
    I --> J[Telephony]
    J --> K[User]
```

## 11.2 Conversation Context

The context retrieval system will retrieve only relevant information.

Examples:

- User prefers Bhojpuri.
- User likes talking about gardening.
- User mentioned knee discomfort recently.
- User has a doctor appointment next week.
- User prefers calls before noon.
- User recently asked to talk to their daughter.

The system should not send the entire user history to the AI provider for every conversation.

## 11.3 Memory Architecture

Saathi will maintain multiple categories of memory.

### User Profile Memory

Long-lived information:

- Preferred name.
- Language.
- Interests.
- Conversation preferences.
- Routine.
- Important personal preferences.

### Conversation Summary Memory

Summaries of prior conversations:

- Topics discussed.
- Relevant concerns.
- Agreed actions.
- Follow-ups.
- Conversation outcome.

### Wellness Context

Structured information:

- Mood observations.
- Energy trends.
- Sleep concerns.
- Activity patterns.
- User-reported concerns.

### Action Memory

Pending tasks:

- Family call requested.
- Appointment needs scheduling.
- Follow-up required.
- User requested a reminder.

Memory creation and retention must be governed by consent and data minimization.

---

# 12. Wellness Intelligence

The wellness module will process user check-ins and structured conversation outcomes.

It will not make medical diagnoses.

## Inputs

- Mood check-ins.
- Energy.
- Stress.
- User-reported sleep.
- Social interactions.
- Activity.
- Conversation signals.
- Assistance requests.

## Processing

The system will:

- Maintain historical wellness trends.
- Identify recurring self-reported patterns.
- Detect repeated concerns.
- Generate rule-based insights.
- Recommend appropriate non-medical actions.
- Suggest human follow-up when warranted.

## Example

If a user repeatedly reports:

- Feeling lonely.
- Not talking to family.
- Low mood.
- Reduced activity.

The system may:

1. Encourage the user to engage in an activity they enjoy.
2. Offer to help them contact someone.
3. With permission, notify a trusted contact that the user would like to talk.
4. Suggest professional support if concerns are persistent or severe.

AI-generated observations will be treated as uncertain signals—not clinical conclusions.

---

# 13. Family Engagement Module

The family engagement module will convert wellness context into appropriate human connection.

## 13.1 Family Call Reminders

The system may create reminders based on:

- User-defined family call frequency.
- Last confirmed meaningful call.
- Elder's request.
- Agreed family schedule.
- Important occasions.

## 13.2 Family Notification

Example:

```text
Saathi Reminder

Your father would like to talk to you.

You haven't had a confirmed conversation in
a few days. A call today might mean a lot.
```

Notification actions:

- Call now.
- Remind me later.
- Mark call completed.
- Schedule a call.

## 13.3 Family Interaction Tracking

The system may record:

- Reminder sent.
- Call scheduled.
- Call completed (user-confirmed).
- Visit planned.
- Visit completed (user-confirmed).

Saathi should not infer that a phone call occurred unless supported by a reliable signal or user confirmation.

## 13.4 Privacy

Family members will only receive information permitted by the elderly user.

Private AI conversations must not be automatically shared with family.

Possible sharing levels:

- No wellness sharing.
- Basic wellness status.
- Selected health reminders.
- Care coordination data.
- Assistance requests.

---

# 14. Preventive Healthcare Module

## 14.1 Health Profile

The health profile will maintain:

- Date of birth / age.
- Medical history.
- Allergies.
- Medications.
- Healthcare providers.
- Preferred hospital.
- Health measurements.
- Screening history.
- Appointment history.

Sensitive data must have strict access controls.

## 14.2 Health Calendar

The health calendar will support:

- Doctor appointments.
- User-defined reminders.
- Doctor-recommended follow-ups.
- Preventive checkups.
- Screening reminders.
- Medication reminders.
- Vaccination reminders.

## 14.3 Reminder Engine

Reminder lifecycle:

```mermaid
flowchart TD
    A[Health Reminder Created] --> B[Reminder Scheduled]
    B --> C[Reminder Due]
    C --> D[Notify Elder]
    D --> E{Action Taken?}
    E -->|Completed| F[Mark Completed]
    E -->|Reschedule| G[Update Schedule]
    E -->|Not Completed| H[Gentle Follow-up]
    H --> I{Elder Needs Help?}
    I -->|Yes| J[Ask Permission to Notify Caretaker]
    I -->|No| K[Reschedule or Close]
```

Health schedules will be based on clinician recommendations, validated guidance, or user-defined schedules rather than arbitrary AI-generated frequencies.

---

# 15. Care Network Module

The care network manages the relationships between elderly users and trusted contacts.

## Capabilities

- Invite caretaker.
- Accept or decline invitation.
- Assign relationship.
- Set primary contact.
- Set secondary contact.
- Configure notification permissions.
- Share selected care information.
- Revoke access.
- Manage multiple caretakers.
- Manage multiple elders for one family account in future.

## Roles

### Elder

Owns their profile and consent settings.

### Primary Caretaker

Receives designated alerts and participates in care coordination.

### Secondary Caretaker

Acts as backup.

### Family Member

Receives permitted information and may participate in care tasks.

Access will be permission-based rather than determined solely by family relationship.

---

# 16. Emergency Assistance Module

Emergency functionality must be separated from normal AI conversation logic.

## 16.1 Emergency Triggers

- User presses SOS.
- User explicitly requests urgent assistance during a call.
- User requests immediate contact with a caretaker.
- Other validated trigger in future integrations.

## 16.2 Emergency Workflow

```mermaid
flowchart TD
    A[Emergency Trigger] --> B[Create Emergency Event]
    B --> C[Validate User and Contacts]
    C --> D[Notify Primary Contact]
    D --> E[Initiate Call / SMS / Push]
    E --> F{Acknowledged?}
    F -->|Yes| G[Track Response]
    F -->|No| H[Escalate to Secondary Contact]
    H --> I[Provide Emergency Services Option]
    G --> J[Close Event]
    I --> K[Track Resolution]
```

## 16.3 Emergency Event Data

- User ID.
- Trigger source.
- Timestamp.
- Location, if permitted.
- Contacts notified.
- Delivery status.
- Acknowledgment status.
- Call status.
- Resolution status.
- Event audit log.

## 16.4 Reliability Requirements

- Idempotent event processing.
- Multiple notification channels where feasible.
- Provider status tracking.
- Retry policy.
- Escalation rules.
- No silent failure.
- Visible acknowledgment.
- Auditability.

Emergency alerts must not depend on an LLM making a correct decision.

---

# 17. Notification Architecture

Notification channels:

- Push notification.
- Voice call.
- SMS.
- In-app notification.

## Notification Types

- Scheduled voice call.
- Missed voice call.
- Wellness reminder.
- Family call reminder.
- Appointment reminder.
- Health checkup reminder.
- Caretaker alert.
- Emergency alert.
- Follow-up reminder.

## Notification Service

Responsibilities:

- Notification creation.
- Channel selection.
- Template rendering.
- Scheduling.
- Provider delivery.
- Retry.
- Delivery status.
- Rate limiting.
- Notification preferences.
- Audit history.

Notifications will be configurable to prevent excessive alerts.

---

# 18. Data Architecture

PostgreSQL will be the primary persistent data store.

## 18.1 Primary Entities

### User

```text
USER
----
id
email
phone
status
created_at
updated_at
```

### User Profile

```text
USER_PROFILE
------------
user_id
display_name
date_of_birth
timezone
preferred_language
address
preferences
created_at
updated_at
```

### Care Network

```text
CARE_RELATIONSHIP
-----------------
id
elder_user_id
caretaker_user_id
relationship
role
status
permissions
created_at
updated_at
```

### Care Contact

```text
CARE_CONTACT
------------
id
elder_user_id
name
relationship
phone
priority
is_primary
is_emergency_contact
created_at
updated_at
```

### Call Schedule

```text
CALL_SCHEDULE
-------------
id
elder_user_id
frequency_type
preferred_time_local
timezone
days_of_week
quiet_hours_start
quiet_hours_end
max_duration_seconds
retry_policy
is_active
next_run_at
created_at
updated_at
```

### Voice Call

```text
VOICE_CALL
----------
id
elder_user_id
schedule_id
scheduled_at
initiated_at
completed_at
call_type
language
provider
provider_call_id
idempotency_key
status
duration_seconds
outcome
retry_count
created_at
```

### Conversation

```text
CONVERSATION
------------
id
user_id
voice_call_id
started_at
ended_at
language
summary
structured_outcome
consent_status
retention_policy
created_at
```

### Wellness Check-in

```text
WELLNESS_CHECKIN
----------------
id
user_id
checkin_date
mood
energy
stress
sleep_quality
social_connection
note
created_at
```

### User Memory

```text
USER_MEMORY
-----------
id
user_id
memory_type
memory_content
source
confidence
consent_status
created_at
updated_at
expires_at
```

### Health Profile

```text
HEALTH_PROFILE
--------------
id
user_id
medical_conditions
allergies
medications
preferred_doctor
preferred_hospital
notes
created_at
updated_at
```

### Health Appointment

```text
HEALTH_APPOINTMENT
------------------
id
user_id
provider_name
appointment_type
scheduled_at
follow_up_at
status
reminder_config
created_at
updated_at
```

### Routine

```text
ROUTINE
-------
id
elder_user_id
title
category
preferred_time_local
frequency
is_active
created_at
updated_at
```

### Routine Completion

```text
ROUTINE_COMPLETION
------------------
id
routine_id
elder_user_id
completion_date
status
note
recorded_at
```

### Health Reminder

```text
HEALTH_REMINDER
---------------
id
user_id
reminder_type
title
description
scheduled_at
frequency
source
status
created_at
updated_at
```

### Family Engagement

```text
FAMILY_ENGAGEMENT
-----------------
id
elder_user_id
caretaker_user_id
engagement_type
scheduled_at
completed_at
status
source
created_at
updated_at
```

### Notification

```text
NOTIFICATION
------------
id
user_id
notification_type
channel
payload
scheduled_at
sent_at
delivery_status
retry_count
created_at
```

### Emergency Event

```text
EMERGENCY_EVENT
---------------
id
elder_user_id
trigger_type
location
status
created_at
resolved_at
```

### Consent

```text
USER_CONSENT
-------------
id
user_id
consent_type
granted
version
granted_at
revoked_at
```

### Subscription

```text
SUBSCRIPTION
------------
id
user_id
plan
status
provider
expires_at
created_at
updated_at
```

### Audit Log

```text
AUDIT_LOG
---------
id
actor_user_id
elder_user_id
action
resource_type
resource_id
details
created_at
```

## 18.2 Data Integrity

Database constraints should enforce:

- Unique user identities.
- Unique daily check-ins where applicable.
- Valid care relationship ownership.
- Unique habit completions per day.
- Valid appointment references.
- Valid emergency contact priority.
- Consistent event state transitions.
- Referential integrity.
- Idempotency keys for external operations where applicable.

---

# 19. API Architecture

All APIs will use REST and JSON.

Base path:

```text
/api/v1
```

Authentication will be enforced at the API layer.

Resource endpoints shared between an elderly user and authorized caretakers are scoped under `/elders/{elder_id}/...` so the backend can enforce role-based and consent-based permissions consistently, including when a caretaker manages multiple elderly profiles in the future.

## 19.1 Identity, User & Consent

```http
POST /auth/register
POST /auth/login
POST /auth/refresh
POST /auth/logout

GET   /users/me
PATCH /users/me
GET   /users/me/preferences
PATCH /users/me/preferences
DELETE /users/me

GET   /elders/{elder_id}/consents
PUT   /elders/{elder_id}/consents/{consent_type}
```

## 19.2 Care Network & Care Contacts

```http
GET    /elders/{elder_id}/care-network
POST   /elders/{elder_id}/care-network/invitations
GET    /care-network/invitations
POST   /care-network/invitations/{id}/accept
POST   /care-network/invitations/{id}/decline
PATCH  /elders/{elder_id}/care-network/{id}/permissions
DELETE /elders/{elder_id}/care-network/{id}

GET    /elders/{elder_id}/care-contacts
POST   /elders/{elder_id}/care-contacts
PATCH  /elders/{elder_id}/care-contacts/{id}
DELETE /elders/{elder_id}/care-contacts/{id}
```

## 19.3 Voice Calls, Conversations & Memory

```http
GET    /elders/{elder_id}/voice/schedules
POST   /elders/{elder_id}/voice/schedules
PATCH  /elders/{elder_id}/voice/schedules/{id}
DELETE /elders/{elder_id}/voice/schedules/{id}

GET    /elders/{elder_id}/voice/calls
GET    /elders/{elder_id}/voice/calls/{id}
POST   /elders/{elder_id}/voice/calls/trigger
POST   /elders/{elder_id}/voice/calls/{id}/retry
POST   /elders/{elder_id}/voice/calls/{id}/cancel

GET    /elders/{elder_id}/conversations
GET    /elders/{elder_id}/conversations/{id}
DELETE /elders/{elder_id}/conversations/{id}

GET    /elders/{elder_id}/memories
DELETE /elders/{elder_id}/memories/{id}
```

## 19.4 Wellness & Daily Routines

```http
POST /elders/{elder_id}/wellness/checkins
GET  /elders/{elder_id}/wellness/checkins
GET  /elders/{elder_id}/wellness/checkins/today
GET  /elders/{elder_id}/wellness/summary
GET  /elders/{elder_id}/wellness/insights

GET    /elders/{elder_id}/routines
POST   /elders/{elder_id}/routines
PATCH  /elders/{elder_id}/routines/{id}
DELETE /elders/{elder_id}/routines/{id}
POST   /elders/{elder_id}/routines/{id}/complete
```

## 19.5 Health Management

```http
GET    /elders/{elder_id}/health/profile
PATCH  /elders/{elder_id}/health/profile

GET    /elders/{elder_id}/health/appointments
POST   /elders/{elder_id}/health/appointments
PATCH  /elders/{elder_id}/health/appointments/{id}
DELETE /elders/{elder_id}/health/appointments/{id}

GET    /elders/{elder_id}/health/reminders
POST   /elders/{elder_id}/health/reminders
PATCH  /elders/{elder_id}/health/reminders/{id}
POST   /elders/{elder_id}/health/reminders/{id}/complete
```

## 19.6 Family Engagement

```http
GET  /elders/{elder_id}/family/engagement
POST /elders/{elder_id}/family/engagement/schedule
POST /elders/{elder_id}/family/engagement/{id}/complete
POST /elders/{elder_id}/family/engagement/{id}/reschedule
```

## 19.7 Emergency

```http
POST /elders/{elder_id}/emergency/trigger
GET  /elders/{elder_id}/emergency/events
GET  /elders/{elder_id}/emergency/events/{id}
POST /elders/{elder_id}/emergency/events/{id}/acknowledge
POST /elders/{elder_id}/emergency/events/{id}/resolve
```

## 19.8 Notifications

```http
GET   /notifications
PATCH /notifications/preferences
POST  /notifications/{id}/acknowledge
```

## 19.9 Subscription

```http
GET  /subscriptions
POST /subscriptions/verify
GET  /subscriptions/entitlements
```

---

# 20. Scheduled Jobs and Background Processing

Background jobs will handle all time-dependent and potentially slow workflows.

## 20.1 Job Types

```text
scheduled_voice_call
voice_call_retry
wellness_followup
family_call_reminder
health_appointment_reminder
preventive_health_reminder
notification_delivery
weekly_wellness_summary
conversation_processing
memory_processing
emergency_escalation
subscription_validation
```

## 20.2 Job Processing Lifecycle

```mermaid
flowchart TD
    A[Job Created] --> B[Persist Job]
    B --> C[Job Due]
    C --> D[Queue]
    D --> E[Worker]
    E --> F[Execute]
    F --> G{Success?}
    G -->|Yes| H[Mark Complete]
    G -->|No| I[Retry Policy]
    I --> J{Retry Allowed?}
    J -->|Yes| D
    J -->|No| K[Dead Letter / Failure]
    K --> L[Alert / Operational Review]
```

Jobs must be durable.

A system restart must not result in the loss of scheduled calls, reminders, or emergency follow-ups.

---

# 21. Offline Architecture

The elder application should support limited offline functionality.

## Local Storage

Room Database:

- User profile cache.
- Care contacts.
- Health reminders.
- Appointments.
- Wellness check-ins.
- Call history.
- Pending user actions.

## Synchronization

```mermaid
flowchart TD
    A[User Action] --> B[Save Locally]
    B --> C[Update UI]
    C --> D[Mark Pending Sync]
    D --> E[Background Sync]
    E --> F[Backend API]
    F --> G{Success?}
    G -->|Yes| H[Mark Synced]
    G -->|No| I[Retry Later]
```

Offline actions:

- View cached profile.
- View previously downloaded reminders.
- View care contacts.
- Record wellness check-in.
- View cached appointments.
- Create permitted local updates.

Online-required actions:

- AI voice call.
- Cloud synchronization.
- Subscription verification.
- Family invitations.
- Emergency contact notifications.
- Cloud-generated insights.

Emergency functionality must clearly indicate when connectivity is unavailable and when alert delivery cannot be confirmed.

---

# 22. Technology Stack

## Android Application

| Area | Technology |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose |
| Design system | Material 3 |
| Architecture | MVVM + Clean Architecture principles |
| Dependency injection | Hilt |
| Navigation | Navigation Compose |
| Network | Retrofit + OkHttp |
| Serialization | Kotlinx Serialization |
| Local database | Room |
| Preferences | DataStore |
| Async | Coroutines + Flow |
| Background tasks | WorkManager |
| Push notifications | Firebase Cloud Messaging |
| Analytics | Privacy-conscious analytics |
| Crash reporting | Firebase Crashlytics |

## Backend

| Area | Technology |
|---|---|
| Language | Python |
| API framework | FastAPI |
| Database | PostgreSQL |
| ORM | SQLAlchemy |
| Migrations | Alembic |
| Cache | Redis |
| Job queue | Redis-backed task queue |
| Scheduler | Background scheduler |
| Authentication | Managed identity / token-based authentication |
| AI orchestration | Provider-abstracted service |
| Telephony | Provider abstraction |
| Speech recognition | Provider abstraction |
| Speech synthesis | Provider abstraction |
| Storage | Object storage |
| Containerization | Docker |
| CI/CD | GitHub Actions |

---

# 23. Security Architecture

Saathi will store personal, emotional, family, and potentially health-related information. Security and privacy are foundational requirements.

## 23.1 Authentication

- Secure authentication.
- Short-lived access tokens.
- Refresh-token rotation where supported.
- Secure token storage.
- Account recovery.
- Device/session management.

## 23.2 Authorization

- Role-based access.
- Resource ownership checks.
- Elder-specific access scope.
- Caregiver permission validation.
- API-level authorization.
- Revocation of caretaker access.

## 23.3 Data Protection

- TLS for communication.
- Encryption at rest.
- Secure storage of credentials.
- Restricted access to sensitive records.
- No sensitive information in ordinary application logs.
- Secure backups.
- Data retention and deletion policies.

## 23.4 AI Privacy

- Explicit consent for AI voice interactions.
- Explicit consent for recording or transcript retention.
- Minimize data sent to AI providers.
- Provider data-retention review.
- No sharing of private conversations by default.
- Ability to disable AI calls.
- Ability to delete retained conversation data.

## 23.5 Emergency Privacy

Location must only be shared according to defined consent and emergency policies.

The system should record:

- Who was notified.
- Why they were notified.
- What information was shared.
- When it was shared.
- Whether the alert was acknowledged.

---

# 24. Reliability and Failure Handling

Saathi must handle failures from external services.

## Potential Failures

- Elder's phone is unreachable.
- Phone is switched off.
- Telephony provider outage.
- AI provider outage.
- Speech recognition failure.
- Speech synthesis failure.
- Notification delivery failure.
- Database failure.
- Queue failure.
- Worker restart.
- Network interruption.
- Invalid contact number.
- User opts out of calls.
- Call is answered but audio fails.

## Reliability Strategies

- Retry with exponential backoff.
- Durable jobs.
- Idempotency.
- Provider timeout handling.
- Circuit breaker where appropriate.
- Dead-letter queue.
- Call status tracking.
- Alternate notification channel.
- Operational alerts.
- Health checks.
- Graceful degradation.

## Voice Failure Example

If a call fails:

1. Record the failure reason.
2. Determine whether retry is permitted.
3. Apply the user's retry policy.
4. Retry within allowed windows.
5. Avoid repeatedly calling the user.
6. Notify the user or caretaker only when configured.
7. Escalate only if the failure meets an explicitly configured rule.

A failed call alone should not be treated as an emergency.

---

# 25. Scalability Strategy

The initial system will be designed for a small user base but must allow gradual growth.

## Phase 1 — MVP

- One backend deployment.
- Managed PostgreSQL.
- Redis.
- Background workers.
- External voice providers.
- Push notification service.
- Object storage if needed.

## Phase 2 — Growth

- Multiple backend instances.
- Horizontal worker scaling.
- Queue partitioning by job type.
- Read replicas if required.
- Voice workload isolation.
- Database performance optimization.
- Rate limiting.

## Phase 3 — Large Scale

Extract modules into services only where justified.

Potential services:

- Voice orchestration.
- Notification service.
- Wellness intelligence.
- Family engagement.
- Health management.

Possible future event infrastructure:

- Kafka or managed event streaming.

Microservices should be introduced based on real scale, ownership, deployment, or reliability needs—not simply because the product has multiple modules.

---

# 26. Deployment Architecture

## Initial Production Deployment

```mermaid
flowchart TD

    Mobile[Android Applications]

    Mobile --> LB[HTTPS / API Gateway]

    LB --> API[FastAPI Backend]

    API --> DB[(Managed PostgreSQL)]
    API --> Redis[(Redis)]
    API --> Queue[Background Queue]

    Queue --> Worker[Background Workers]
    Worker --> Scheduler[Scheduler]

    Worker --> Telephony[Voice Provider]
    Worker --> AI[AI Provider]
    Worker --> Speech[STT / TTS]
    Worker --> Push[FCM]
    Worker --> SMS[SMS Provider]

    API --> Monitoring[Monitoring & Logs]
    Worker --> Monitoring
```

## Environments

- Development.
- Staging.
- Production.

Each environment must have separate:

- Database.
- Credentials.
- Secrets.
- Provider configurations.
- Application configuration.

---

# 27. Observability

The platform must provide sufficient visibility to identify failures quickly.

## Application Metrics

- API response latency.
- API error rate.
- Request count.
- Database latency.
- Queue depth.
- Worker utilization.
- Job completion rate.
- Retry rate.

## Voice Metrics

- Calls scheduled.
- Calls initiated.
- Calls answered.
- Calls completed.
- No-answer rate.
- Failed-call rate.
- Average duration.
- Provider errors.
- Speech recognition errors.
- AI latency.
- Speech synthesis latency.
- Cost per completed call.

## Care Metrics

- Wellness check-ins completed.
- Family reminders delivered.
- Family interaction completion.
- Health reminders completed.
- Assistance requests.
- Emergency events.
- Notification delivery and acknowledgment.

Metrics must be aggregated and privacy-preserving. Monitoring should not expose sensitive conversation content.

---

# 28. Performance Targets

These are initial engineering objectives, not measured guarantees.

| Metric | Initial Target |
|---|---|
| Ordinary API response P95 | Less than 300 ms |
| Dashboard load | Less than 2 seconds under normal network conditions |
| Check-in local save | Near-instant |
| Job scheduling accuracy | Within 1 minute under normal conditions |
| Notification processing | Near real-time, provider-dependent |
| Voice call initiation | Within 1 minute of scheduled time under normal conditions |
| Backend availability | 99.9% target after maturity |
| Duplicate calls from retries | Zero through idempotency controls |
| Duplicate emergency events | Prevented through idempotency |
| Data synchronization | Eventual consistency |

Voice latency targets will be defined separately because speech, AI generation, and telephony introduce external latency.

---

# 29. Data Retention and Privacy

Different data types will have different retention requirements.

| Data | Proposed Handling |
|---|---|
| Account data | Retained while account is active |
| Health profile | Retained with user control |
| Check-ins | Retained for longitudinal wellness insights |
| Call metadata | Retained for operational history |
| Raw audio | Disabled by default unless explicitly consented to |
| Transcripts | Optional retention with consent |
| AI summaries | Retained only when needed and permitted |
| Emergency events | Retained according to security and operational policy |
| Logs | Avoid personal and sensitive data |
| Backups | Encrypted and subject to defined retention |

Users should have access to account deletion and appropriate data export mechanisms.

---

# 30. Cost Architecture

The largest variable cost is likely to be voice interaction and AI processing.

Potential cost drivers:

- Telephony minutes.
- Speech recognition.
- Speech synthesis.
- LLM token consumption.
- SMS.
- Storage.
- Database.
- Infrastructure.
- Monitoring.

## Cost Optimization

- Use bounded call duration.
- Limit unnecessary retries.
- Use compact context.
- Summarize conversations.
- Avoid sending full histories to AI.
- Use smaller models for simple tasks.
- Use deterministic logic for reminders and scheduling.
- Process non-urgent insights asynchronously.
- Track cost per active elder.
- Track cost per completed voice call.
- Track cost per subscription.

The architecture must support measuring the marginal cost of caring for one additional user.

---

# 31. Development and Release Architecture

## CI/CD Pipeline

```mermaid
flowchart LR
    A[Developer Commit] --> B[GitHub]
    B --> C[Automated Tests]
    C --> D[Lint / Static Analysis]
    D --> E[Build Docker Image]
    E --> F[Deploy Staging]
    F --> G[Integration Tests]
    G --> H[Smoke Tests]
    H --> I[Production Release]
    I --> J[Monitoring]
```

## Backend Tests

- Unit tests.
- API integration tests.
- Database tests.
- Authorization tests.
- Queue tests.
- Scheduler tests.
- Provider contract tests.
- Failure recovery tests.
- Idempotency tests.
- Emergency workflow tests.

## Android Tests

- ViewModel tests.
- Repository tests.
- Navigation tests.
- UI tests.
- Offline synchronization tests.
- Notification tests.
- Accessibility tests.

---

# 32. MVP Scope

The MVP will validate the core care experience.

## Must Have

### User and Care Network

- Elder account.
- Profile.
- Preferred language.
- Caretaker invitation.
- Emergency contact.
- Consent management.

### Voice Companion

- Scheduled outbound calls.
- One or more supported languages.
- Conversational wellness interaction.
- User-specific context.
- Call history.
- Call status.
- Configurable call frequency.
- Opt-out and quiet hours.

### Wellness & Routines

- Mood.
- Energy.
- Emotional check-in.
- Lightweight daily routine reminders (walking, hydration, sleep).
- Basic wellness history.
- Simple trends.

### Family Connection

- Caretaker notification.
- Family call reminder.
- Elder-requested callback workflow.
- Basic shared care information.

### Health Management

- Health profile.
- Doctor details.
- Appointment tracking.
- User-configured reminders.
- Follow-up reminders.
- Basic health calendar.

### Emergency

- SOS.
- Trusted contact notification.
- Call caretaker.
- Emergency profile.
- Alert acknowledgment.
- Basic escalation workflow.

### Platform

- Backend APIs.
- Database.
- Durable background queue.
- Notification service.
- Monitoring.
- Secure authentication.
- Basic subscription entitlement gating (pilot/beta tiers; full payment gateway integration staged for launch).

---

# 33. Features Deferred Beyond MVP

- Advanced predictive health analytics.
- Medical diagnosis.
- Wearable integrations.
- Automatic fall detection.
- Hospital system integrations.
- Smart home integrations.
- Multiple AI personalities.
- Video calls.
- Social networking.
- Senior community marketplace.
- Advanced family care scheduling.
- Advanced voice emotion detection.
- AI-generated medical recommendations.
- Full healthcare provider ecosystem.

These will be evaluated after the core product is validated.

---

# 34. Development Roadmap

## Phase 1 — Foundation

- Backend structure.
- Authentication.
- User profile.
- Care network.
- Database.
- Android application foundation.
- CI/CD.

## Phase 2 — Voice Companion

- Call scheduling.
- Telephony integration.
- STT integration.
- TTS integration.
- AI conversation engine.
- Call lifecycle.
- Call history.
- Language preferences.

## Phase 3 — Wellness

- Daily check-in.
- Daily routines and completions.
- Conversation summaries.
- Wellness history.
- Basic insights.
- Follow-up logic.

## Phase 4 — Family Connection

- Caretaker application experience.
- Notifications.
- Call reminders.
- Elder requests.
- Shared care schedule.

## Phase 5 — Health Management

- Health profile.
- Appointments.
- Health reminders.
- Follow-up workflows.
- Health calendar.

## Phase 6 — Emergency

- SOS.
- Contact notification.
- Emergency acknowledgment.
- Escalation.
- Location-sharing consent.

## Phase 7 — Beta & Validation

- Testing.
- Elder usability testing.
- Family testing.
- Voice quality validation.
- Privacy review.
- Cost evaluation.
- Subscription & entitlement verification.
- Reliability assessment.
- Pilot deployment.

---

# 35. Key Technical Risks

| Risk | Impact | Mitigation |
|---|---|---|
| AI generates inappropriate responses | Loss of trust / user harm | Safety policies, validation, bounded prompts, escalation |
| AI misunderstands elderly speech | Frustrating conversation | Language testing, repeat/clarify, graceful fallback |
| Telephony provider failure | Missed calls | Provider abstraction, retries, monitoring |
| Calls become repetitive | Reduced engagement | Context-aware conversations, varied prompts |
| Excessive notifications | User fatigue | Preferences, rate limits, notification prioritization |
| Sensitive data leakage | Privacy harm | Encryption, permissions, minimization |
| False wellness concerns | Unnecessary family anxiety | Conservative detection and user consent |
| Emergency alert failure | Potential severe harm | Multiple channels, acknowledgment, failure visibility |
| High voice costs | Unsustainable economics | Usage limits, duration limits, cost monitoring |
| Elder cannot use app | Poor adoption | Voice-first experience, accessible UI, assisted onboarding |
| Family misuses information | Loss of trust | Granular permissions and auditability |
| False assumptions about health | Medical risk | Clinician-guided reminders, no diagnosis |

---

# 36. Architectural Decisions

| Decision | Selected Approach | Reason |
|---|---|---|
| Backend | Modular monolith | Faster MVP development |
| API | REST | Simple client integration |
| Database | PostgreSQL | Reliable relational data and transactions |
| Android | Kotlin + Compose | Native accessibility and maintainability |
| Background processing | Durable queue + workers | Reliable calls, reminders, retries |
| Voice calls | External telephony provider | Avoid telecom infrastructure development |
| AI | Provider abstraction | Flexibility and cost optimization |
| Speech | Provider abstraction | Language and voice flexibility |
| Scheduling | Persistent backend scheduler | Calls/reminders survive restarts |
| Cache | Redis | Queue, caching and transient state |
| Notifications | FCM + SMS + telephony | Multi-channel delivery |
| Architecture | Event-driven modules | Separation of concerns |
| Deployment | Managed infrastructure | Lower operational burden |
| AI safety | AI proposes, backend validates actions | Reliable and controlled execution |

---

# 37. Future Evolution

As Saathi grows, the architecture may evolve into independently deployed services.

Potential future domains:

- Voice & Conversation Platform.
- Wellness Intelligence.
- Family Engagement.
- Health Management.
- Emergency Coordination.
- Notification Platform.
- Identity & Care Network.

The extraction of these services will be driven by:

- Workload isolation.
- Independent scaling.
- Reliability requirements.
- Engineering ownership.
- Deployment frequency.
- Data boundaries.
- Operational requirements.

Until then, modular boundaries inside the monolith will provide sufficient separation.

---

# 38. Final Architecture Principle

Saathi is not fundamentally a mobile application.

It is a proactive care system in which mobile applications provide interfaces, the backend manages care workflows, AI provides conversational capability, and notification and voice systems help connect elderly users with the people and services that matter.

The architecture must support one fundamental product promise:

**Saathi should remember to check in, understand when someone may need support, and help turn that understanding into meaningful care—while respecting the elderly person's independence, dignity, privacy, and control.**

---

# Appendix A — Simplified Architecture Summary

```text
                 ┌──────────────────────────┐
                 │     Elder Android App    │
                 └────────────┬─────────────┘
                              │
                 ┌────────────▼─────────────┐
                 │     Family App / Web     │
                 └────────────┬─────────────┘
                              │
                        HTTPS / REST
                              │
                 ┌────────────▼─────────────┐
                 │     FastAPI Backend      │
                 │     Modular Monolith     │
                 └────────────┬─────────────┘
                              │
     ┌────────────────────────┼─────────────────────────┐
     │                        │                         │
┌────▼─────┐            ┌─────▼──────┐           ┌──────▼──────┐
│ Postgres │            │   Redis    │           │ Job Workers │
│ Database │            │ Cache/Queue│           │ & Scheduler │
└──────────┘            └────────────┘           └──────┬──────┘
                                                        │
                            ┌───────────────────────────┼─────────────┐
                            │                           │             │
                     ┌──────▼───────┐             ┌─────▼────┐ ┌────▼────┐
                     │ Voice Engine │             │   FCM    │ │   SMS   │
                     └──────┬───────┘             └──────────┘ └─────────┘
                            │
              ┌─────────────┼─────────────┐
              │             │             │
         Telephony        STT/AI         TTS
              │
              ▼
         Elder Phone
```

---

# Appendix B — MVP Success Criteria

The architecture will be considered ready for initial beta when:

- An elder can register and configure their care profile.
- A caretaker can be invited and consented to.
- A voice call can be scheduled and initiated reliably.
- The elder can hold a basic natural conversation in a supported language.
- Call outcomes are persisted.
- Missed calls follow a configurable retry policy.
- Wellness information is stored securely.
- Family call reminders can be generated and delivered.
- Health appointments and reminders can be created and tracked.
- Emergency contacts can be notified through supported channels.
- Sensitive information is access-controlled.
- The system has basic operational monitoring.
- The system can recover from worker restarts without losing scheduled work.

---

**End of Document — Saathi HLD v1.0**
