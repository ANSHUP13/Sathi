package com.saathi.app.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class EmergencyContactRegistrationInput(
    val name: String,
    val relationship: String,
    @SerialName("phone_e164") val phoneE164: String,
)

@Serializable
data class HealthSummaryRegistrationInput(
    @SerialName("medical_conditions") val medicalConditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    @SerialName("preferred_hospital_name") val preferredHospitalName: String? = null,
    val notes: String? = null,
)

@Serializable
data class RegisterRequest(
    @SerialName("account_type") val accountType: String,
    @SerialName("phone_e164") val phoneE164: String? = null,
    val email: String? = null,
    val password: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("date_of_birth") val dateOfBirth: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val address: Map<String, String>? = null,
    @SerialName("emergency_contact") val emergencyContact: EmergencyContactRegistrationInput? = null,
    @SerialName("health_info") val healthInfo: HealthSummaryRegistrationInput? = null,
    @SerialName("device_id") val deviceId: String,
)

@Serializable
data class LoginRequest(
    val identifier: String,
    val password: String,
    @SerialName("device_id") val deviceId: String,
)

@Serializable
data class GoogleAuthRequest(
    @SerialName("id_token") val idToken: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("account_type") val accountType: String = "elder",
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("date_of_birth") val dateOfBirth: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val address: Map<String, String>? = null,
    @SerialName("emergency_contact") val emergencyContact: EmergencyContactRegistrationInput? = null,
    @SerialName("health_info") val healthInfo: HealthSummaryRegistrationInput? = null,
)

@Serializable
data class RefreshRequest(
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("device_id") val deviceId: String,
)

@Serializable
data class UserProfileDto(
    val id: String,
    val email: String? = null,
    @SerialName("phone_e164") val phoneE164: String? = null,
    @SerialName("account_type") val accountType: String,
    val status: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("preferred_name") val preferredName: String? = null,
    val timezone: String,
    @SerialName("preferred_language") val preferredLanguage: String,
    @SerialName("setup_completed") val setupCompleted: Boolean = false,
)

@Serializable
data class ElderSetupRequest(
    @SerialName("display_name") val displayName: String? = null,
    val age: Int,
    val education: String? = null,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val city: String? = null,
    @SerialName("living_situation") val livingSituation: String? = null,
    @SerialName("medical_conditions") val medicalConditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    @SerialName("preferred_hospital_name") val preferredHospitalName: String? = null,
    @SerialName("health_notes") val healthNotes: String? = null,
    val interests: List<String> = emptyList(),
    @SerialName("emergency_contact") val emergencyContact: EmergencyContactRegistrationInput,
    @SerialName("allow_ai_voice_calls") val allowAiVoiceCalls: Boolean = true,
)

@Serializable
data class ElderProfileBundleResponse(
    @SerialName("display_name") val displayName: String = "",
    val email: String? = null,
    @SerialName("phone_e164") val phoneE164: String? = null,
    val age: Int? = null,
    val education: String? = null,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val city: String? = null,
    @SerialName("living_situation") val livingSituation: String? = null,
    @SerialName("medical_conditions") val medicalConditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    @SerialName("preferred_hospital_name") val preferredHospitalName: String? = null,
    @SerialName("health_notes") val healthNotes: String? = null,
    val interests: List<String> = emptyList(),
    @SerialName("emergency_contact") val emergencyContact: EmergencyContactRegistrationInput? = null,
    @SerialName("allow_ai_voice_calls") val allowAiVoiceCalls: Boolean = true,
    @SerialName("setup_completed") val setupCompleted: Boolean = false,
)

@Serializable
data class AuthTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Int,
    @SerialName("is_new_user") val isNewUser: Boolean = false,
    val user: UserProfileDto,
)

@Serializable
data class ConsentItemDto(
    @SerialName("consent_type") val consentType: String,
    val granted: Boolean,
    val version: String,
)

@Serializable
data class ConsentListResponse(val items: List<ConsentItemDto>)

@Serializable
data class UpdateConsentRequest(val granted: Boolean, val version: String = "1.0")

@Serializable
data class VoiceCallDto(
    val id: String,
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("scheduled_at") val scheduledAt: String,
    val status: String,
    val language: String,
)

@Serializable
data class WellnessCheckinInput(
    @SerialName("checkin_date") val checkinDate: String,
    val mood: Int? = null,
    val energy: Int? = null,
    val note: String? = null,
    @SerialName("client_mutation_id") val clientMutationId: String? = null,
)

@Serializable
data class WellnessCheckinDto(
    val id: String,
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("checkin_date") val checkinDate: String,
    val mood: Int? = null,
    val energy: Int? = null,
    val source: String,
)

@Serializable
data class WellnessSummaryDto(
    @SerialName("window_days") val windowDays: Int,
    @SerialName("checkin_count") val checkinCount: Int,
    @SerialName("avg_mood") val avgMood: Double? = null,
    @SerialName("avg_energy") val avgEnergy: Double? = null,
    @SerialName("trend_direction") val trendDirection: String,
)

@Serializable
data class RoutineDto(
    val id: String,
    val title: String,
    val category: String,
    @SerialName("is_active") val isActive: Boolean,
    @SerialName("completed_today") val completedToday: Boolean = false,
)

@Serializable
data class RoutineListResponse(val items: List<RoutineDto>)

@Serializable
data class RoutineCompleteRequest(
    @SerialName("completion_date") val completionDate: String,
    val status: String = "completed",
    @SerialName("client_mutation_id") val clientMutationId: String? = null,
)

@Serializable
data class HealthReminderDto(
    val id: String,
    val title: String,
    @SerialName("reminder_type") val reminderType: String,
    @SerialName("scheduled_at") val scheduledAt: String,
    val status: String,
    val description: String? = null,
    val frequency: String = "once",
    val source: String = "user",
)

@Serializable
data class HealthReminderCreateRequest(
    @SerialName("reminder_type") val reminderType: String = "medication",
    val title: String,
    val description: String? = null,
    @SerialName("scheduled_at") val scheduledAt: String,
    val frequency: String = "daily",
    val source: String = "user",
)

@Serializable
data class HealthReminderListResponse(val items: List<HealthReminderDto>)

@Serializable
data class CareContactDto(
    val id: String,
    val name: String,
    val relationship: String,
    @SerialName("phone_e164") val phoneE164: String,
    val priority: Int,
    @SerialName("is_primary") val isPrimary: Boolean,
)

@Serializable
data class CareContactListResponse(val items: List<CareContactDto>)

@Serializable
data class FamilyEngagementDto(
    val id: String,
    val title: String,
    @SerialName("engagement_type") val engagementType: String,
    val status: String,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
)

@Serializable
data class FamilyEngagementListResponse(val items: List<FamilyEngagementDto>)

@Serializable
data class EmergencyTriggerRequest(
    @SerialName("trigger_type") val triggerType: String = "sos_button",
)

@Serializable
data class EmergencyDispatchDto(
    val channel: String,
    @SerialName("escalation_tier") val escalationTier: Int,
    @SerialName("delivery_status") val deliveryStatus: String,
    @SerialName("is_live_dispatch") val isLiveDispatch: Boolean = false,
)

@Serializable
data class EmergencyEventDto(
    val id: String,
    val status: String,
    @SerialName("trigger_type") val triggerType: String,
    val dispatches: List<EmergencyDispatchDto> = emptyList(),
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class CompanionSessionStartRequest(
    val language: String? = null,
    @SerialName("session_mode") val sessionMode: String = "manual",
    @SerialName("reminder_title") val reminderTitle: String? = null,
)

@Serializable
data class CompanionSessionStartResponse(
    @SerialName("session_id") val sessionId: String,
    @SerialName("elder_user_id") val elderUserId: String,
    val language: String,
    val status: String,
    @SerialName("greeting_text") val greetingText: String,
    @SerialName("representative_name") val representativeName: String? = null,
    @SerialName("representative_phone_e164") val representativePhoneE164: String? = null,
)

@Serializable
data class CompanionTurnRequest(
    @SerialName("user_text") val userText: String,
    val language: String? = null,
)

@Serializable
data class EmergencyTransferDetailsDto(
    @SerialName("emergency_event_id") val emergencyEventId: String,
    @SerialName("emergency_status") val emergencyStatus: String,
    @SerialName("urgency_level") val urgencyLevel: String,
    @SerialName("transfer_reason") val transferReason: String,
    @SerialName("detected_symptoms") val detectedSymptoms: List<String> = emptyList(),
    @SerialName("latest_user_utterance") val latestUserUtterance: String,
    @SerialName("representative_name") val representativeName: String,
    @SerialName("representative_relationship") val representativeRelationship: String? = null,
    @SerialName("representative_phone_e164") val representativePhoneE164: String? = null,
    @SerialName("elder_name") val elderName: String,
    @SerialName("elder_phone_e164") val elderPhoneE164: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String,
    val city: String? = null,
    @SerialName("medical_conditions") val medicalConditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    @SerialName("preferred_hospital") val preferredHospital: String? = null,
    @SerialName("health_notes") val healthNotes: String? = null,
    @SerialName("handoff_summary_text") val handoffSummaryText: String,
    @SerialName("dispatched_contacts_count") val dispatchedContactsCount: Int = 0,
)

@Serializable
data class CompanionTurnResponse(
    @SerialName("session_id") val sessionId: String,
    @SerialName("call_status") val callStatus: String,
    @SerialName("reply_text") val replyText: String,
    val intent: String,
    @SerialName("detected_language") val detectedLanguage: String? = null,
    val severity: String = "normal",
    @SerialName("grievance_summary") val grievanceSummary: String? = null,
    val action: String,
    @SerialName("is_emergency") val isEmergency: Boolean,
    @SerialName("urgency_level") val urgencyLevel: String,
    @SerialName("detected_symptoms") val detectedSymptoms: List<String> = emptyList(),
    @SerialName("transfer_details") val transferDetails: EmergencyTransferDetailsDto? = null,
    @SerialName("completed_reminder_ids") val completedReminderIds: List<String> = emptyList(),
    @SerialName("completed_routine_ids") val completedRoutineIds: List<String> = emptyList(),
    @SerialName("should_end_call") val shouldEndCall: Boolean = false,
)


@Serializable
data class CareRelationshipDto(
    val id: String,
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("caretaker_user_id") val caretakerUserId: String? = null,
    val relationship: String,
    val status: String,
)

@Serializable
data class CareRelationshipListResponse(val items: List<CareRelationshipDto>)

@Serializable
data class ConversationMessageDto(
    val role: String,
    val text: String,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class ConversationDto(
    val id: String,
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("started_at") val startedAt: String,
    val language: String = "hi-IN",
    val summary: String? = null,
    val messages: List<ConversationMessageDto> = emptyList(),
)

@Serializable
data class ConversationPageResponse(val items: List<ConversationDto>)

@Serializable
data class LinkedElderDto(
    @SerialName("relationship_id") val relationshipId: String,
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("elder_name") val elderName: String,
    @SerialName("elder_phone") val elderPhone: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val city: String? = null,
    val relationship: String,
    val role: String,
    val permissions: Map<String, Boolean> = emptyMap(),
)

@Serializable
data class LinkedElderListResponse(val items: List<LinkedElderDto>)

@Serializable
data class ElderDetailsDto(
    @SerialName("elder_user_id") val elderUserId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String = "hi-IN",
    val age: Int? = null,
    val city: String? = null,
    @SerialName("living_situation") val livingSituation: String? = null,
    val interests: List<String> = emptyList(),
    @SerialName("medical_conditions") val medicalConditions: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    @SerialName("preferred_hospital_name") val preferredHospitalName: String? = null,
    @SerialName("health_notes") val healthNotes: String? = null,
)

@Serializable
data class ElderDetailsPatchRequest(
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("preferred_name") val preferredName: String? = null,
    @SerialName("preferred_language") val preferredLanguage: String? = null,
    val age: Int? = null,
    val city: String? = null,
    @SerialName("living_situation") val livingSituation: String? = null,
    val interests: List<String>? = null,
    @SerialName("medical_conditions") val medicalConditions: List<String>? = null,
    val allergies: List<String>? = null,
    @SerialName("preferred_hospital_name") val preferredHospitalName: String? = null,
    @SerialName("health_notes") val healthNotes: String? = null,
)

@Serializable
data class LinkElderRequest(
    @SerialName("elder_contact") val elderContact: String,
    val relationship: String = "family",
)

@Serializable
data class UpdateLinkedElderRequest(
    val relationship: String,
)

@Serializable
data class RoutineCreateRequest(
    val title: String,
    val category: String = "other",
    val frequency: String = "daily",
)

@Serializable
data class EmergencyEventPageResponse(
    val items: List<EmergencyEventDto> = emptyList(),
)

@Serializable
data class EmergencyResolveRequest(
    @SerialName("false_alarm") val falseAlarm: Boolean = false,
    @SerialName("resolution_note") val resolutionNote: String? = null,
)

@Serializable
data class CareContactCreateRequest(
    val name: String,
    val relationship: String,
    @SerialName("phone_e164") val phoneE164: String,
    val priority: Int = 1,
    @SerialName("is_primary") val isPrimary: Boolean = false,
    @SerialName("is_emergency_contact") val isEmergencyContact: Boolean = true,
)

@Serializable
data class MissedReminderReportRequest(
    val attempts: Int = 3,
)

@Serializable
data class MissedReminderReportResponse(
    val status: String,
    @SerialName("notified_contacts") val notifiedContacts: Int = 0,
)

@Serializable
data class NotificationDto(
    val id: String,
    @SerialName("notification_type") val notificationType: String,
    val title: String,
    val body: String,
    @SerialName("acknowledged_at") val acknowledgedAt: String? = null,
    @SerialName("payload_json") val payloadJson: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class NotificationPageResponse(
    val items: List<NotificationDto> = emptyList(),
)

@Serializable
data class HealthReminderPatchRequest(
    @SerialName("reminder_type") val reminderType: String? = null,
    val title: String? = null,
    val description: String? = null,
    @SerialName("scheduled_at") val scheduledAt: String? = null,
    val frequency: String? = null,
)

@Serializable
data class RoutinePatchRequest(
    val title: String? = null,
)

@Serializable
data class CareContactPatchRequest(
    val name: String? = null,
    val relationship: String? = null,
    @SerialName("phone_e164") val phoneE164: String? = null,
    @SerialName("is_primary") val isPrimary: Boolean? = null,
)
