package com.saathi.app.core.network

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface SaathiApiService {
    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequest): AuthTokenResponse

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): AuthTokenResponse

    @POST("auth/google")
    suspend fun googleAuth(@Body request: GoogleAuthRequest): AuthTokenResponse

    @POST("auth/refresh")
    suspend fun refresh(@Body request: RefreshRequest): Response<AuthTokenResponse>

    @GET("users/me")
    suspend fun getMe(): UserProfileDto

    @GET("users/me/elder-setup")
    suspend fun getElderProfileBundle(): ElderProfileBundleResponse

    @POST("users/me/elder-setup")
    suspend fun completeElderSetup(@Body request: ElderSetupRequest): UserProfileDto

    @GET("elders/{elderId}/consents")
    suspend fun listConsents(@Path("elderId") elderId: String): ConsentListResponse

    @PUT("elders/{elderId}/consents/{consentType}")
    suspend fun updateConsent(
        @Path("elderId") elderId: String,
        @Path("consentType") consentType: String,
        @Body request: UpdateConsentRequest,
    ): ConsentItemDto

    @POST("elders/{elderId}/voice/calls/trigger")
    suspend fun triggerCall(
        @Path("elderId") elderId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): VoiceCallDto

    @POST("elders/{elderId}/voice/companion/sessions")
    suspend fun startCompanionSession(
        @Path("elderId") elderId: String,
        @Body request: CompanionSessionStartRequest = CompanionSessionStartRequest(),
    ): CompanionSessionStartResponse

    @POST("elders/{elderId}/voice/companion/sessions/{sessionId}/turns")
    suspend fun sendCompanionTurn(
        @Path("elderId") elderId: String,
        @Path("sessionId") sessionId: String,
        @Body request: CompanionTurnRequest,
    ): CompanionTurnResponse

    @POST("elders/{elderId}/voice/companion/sessions/{sessionId}/end")
    suspend fun endCompanionSession(
        @Path("elderId") elderId: String,
        @Path("sessionId") sessionId: String,
    ): VoiceCallDto

    @POST("elders/{elderId}/wellness/checkins")
    suspend fun submitCheckin(
        @Path("elderId") elderId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: WellnessCheckinInput,
    ): WellnessCheckinDto

    @GET("elders/{elderId}/wellness/summary")
    suspend fun getWellnessSummary(
        @Path("elderId") elderId: String,
        @Query("window_days") windowDays: Int = 7,
    ): WellnessSummaryDto

    @GET("elders/{elderId}/routines")
    suspend fun listRoutines(@Path("elderId") elderId: String): RoutineListResponse

    @POST("elders/{elderId}/routines")
    suspend fun createRoutine(
        @Path("elderId") elderId: String,
        @Body request: RoutineCreateRequest,
    ): RoutineDto

    @retrofit2.http.PATCH("elders/{elderId}/routines/{routineId}")
    suspend fun updateRoutine(
        @Path("elderId") elderId: String,
        @Path("routineId") routineId: String,
        @Body request: RoutinePatchRequest,
    ): RoutineDto

    @retrofit2.http.DELETE("elders/{elderId}/routines/{routineId}")
    suspend fun deleteRoutine(
        @Path("elderId") elderId: String,
        @Path("routineId") routineId: String,
    ): Response<Unit>

    @POST("elders/{elderId}/routines/{routineId}/complete")
    suspend fun completeRoutine(
        @Path("elderId") elderId: String,
        @Path("routineId") routineId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: RoutineCompleteRequest,
    ): Response<Unit>

    @GET("elders/{elderId}/health/reminders")
    suspend fun listHealthReminders(@Path("elderId") elderId: String): HealthReminderListResponse

    @POST("elders/{elderId}/health/reminders")
    suspend fun createHealthReminder(
        @Path("elderId") elderId: String,
        @Body request: HealthReminderCreateRequest,
    ): HealthReminderDto

    @retrofit2.http.PATCH("elders/{elderId}/health/reminders/{reminderId}")
    suspend fun updateHealthReminder(
        @Path("elderId") elderId: String,
        @Path("reminderId") reminderId: String,
        @Body request: HealthReminderPatchRequest,
    ): HealthReminderDto

    @retrofit2.http.DELETE("elders/{elderId}/health/reminders/{reminderId}")
    suspend fun deleteHealthReminder(
        @Path("elderId") elderId: String,
        @Path("reminderId") reminderId: String,
    ): Response<Unit>

    @POST("elders/{elderId}/health/reminders/{reminderId}/complete")
    suspend fun completeHealthReminder(
        @Path("elderId") elderId: String,
        @Path("reminderId") reminderId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
    ): HealthReminderDto

    @POST("elders/{elderId}/health/reminders/{reminderId}/missed")
    suspend fun reportMissedReminder(
        @Path("elderId") elderId: String,
        @Path("reminderId") reminderId: String,
        @Body request: MissedReminderReportRequest,
    ): MissedReminderReportResponse

    @GET("elders/{elderId}/care-contacts")
    suspend fun listCareContacts(@Path("elderId") elderId: String): CareContactListResponse

    @POST("elders/{elderId}/care-contacts")
    suspend fun createCareContact(
        @Path("elderId") elderId: String,
        @Body request: CareContactCreateRequest,
    ): CareContactDto

    @retrofit2.http.PATCH("elders/{elderId}/care-contacts/{contactId}")
    suspend fun updateCareContact(
        @Path("elderId") elderId: String,
        @Path("contactId") contactId: String,
        @Body request: CareContactPatchRequest,
    ): CareContactDto

    @retrofit2.http.DELETE("elders/{elderId}/care-contacts/{contactId}")
    suspend fun deleteCareContact(
        @Path("elderId") elderId: String,
        @Path("contactId") contactId: String,
    ): Response<Unit>

    @GET("elders/{elderId}/family/engagement")
    suspend fun listFamilyEngagement(@Path("elderId") elderId: String): FamilyEngagementListResponse

    @POST("elders/{elderId}/emergency/trigger")
    suspend fun triggerEmergency(
        @Path("elderId") elderId: String,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body request: EmergencyTriggerRequest = EmergencyTriggerRequest(),
    ): EmergencyEventDto

    @GET("elders/{elderId}/emergency/events/{eventId}")
    suspend fun getEmergencyEvent(
        @Path("elderId") elderId: String,
        @Path("eventId") eventId: String,
    ): EmergencyEventDto

    @GET("elders/{elderId}/emergency/events")
    suspend fun listEmergencyEvents(
        @Path("elderId") elderId: String,
        @Query("limit") limit: Int = 10,
    ): EmergencyEventPageResponse

    @POST("elders/{elderId}/emergency/events/{eventId}/acknowledge")
    suspend fun acknowledgeEmergencyEvent(
        @Path("elderId") elderId: String,
        @Path("eventId") eventId: String,
    ): EmergencyEventDto

    @POST("elders/{elderId}/emergency/events/{eventId}/resolve")
    suspend fun resolveEmergencyEvent(
        @Path("elderId") elderId: String,
        @Path("eventId") eventId: String,
        @Body request: EmergencyResolveRequest = EmergencyResolveRequest(),
    ): EmergencyEventDto

    @GET("care-network/elders")
    suspend fun listLinkedElders(): LinkedElderListResponse

    @POST("care-network/link-elder")
    suspend fun linkElder(@Body request: LinkElderRequest): LinkedElderDto

    @retrofit2.http.PATCH("care-network/elders/{relationshipId}")
    suspend fun updateLinkedElder(
        @Path("relationshipId") relationshipId: String,
        @Body request: UpdateLinkedElderRequest,
    ): LinkedElderDto

    @GET("care-network/invitations")
    suspend fun listCareNetworkInvitations(): CareRelationshipListResponse

    @POST("care-network/invitations/{id}/accept")
    suspend fun acceptCareInvitation(@Path("id") id: String): CareRelationshipDto

    @POST("care-network/invitations/{id}/decline")
    suspend fun declineCareInvitation(@Path("id") id: String): CareRelationshipDto

    @GET("elders/{elderId}/details")
    suspend fun getElderDetails(@Path("elderId") elderId: String): ElderDetailsDto

    @retrofit2.http.PATCH("elders/{elderId}/details")
    suspend fun updateElderDetails(
        @Path("elderId") elderId: String,
        @Body request: ElderDetailsPatchRequest,
    ): ElderDetailsDto

    @GET("notifications")
    suspend fun listNotifications(@Query("limit") limit: Int = 20): NotificationPageResponse

    @POST("notifications/{id}/acknowledge")
    suspend fun acknowledgeNotification(@Path("id") notificationId: String): NotificationDto

    @GET("elders/{elderId}/conversations")
    suspend fun listConversations(
        @Path("elderId") elderId: String,
        @Query("limit") limit: Int = 20,
    ): ConversationPageResponse

    @GET("elders/{elderId}/conversations/{conversationId}")
    suspend fun getConversation(
        @Path("elderId") elderId: String,
        @Path("conversationId") conversationId: String,
    ): ConversationDto
}
