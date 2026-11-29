package com.saathi.app

import com.saathi.app.core.network.EmergencyContactRegistrationInput
import com.saathi.app.core.network.GoogleAuthRequest
import com.saathi.app.core.network.HealthSummaryRegistrationInput
import com.saathi.app.core.network.RegisterRequest
import com.saathi.app.core.network.WellnessCheckinInput
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiSerializationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun wellnessCheckinSerializationRoundTrip() {
        val input = WellnessCheckinInput(
            checkinDate = "2026-11-28",
            mood = 4,
            energy = 3,
            note = "Good morning walk",
            clientMutationId = "550e8400-e29b-41d4-a716-446655440000",
        )
        val encoded = json.encodeToString(input)
        val decoded = json.decodeFromString<WellnessCheckinInput>(encoded)
        assertEquals(input, decoded)
    }

    @Test
    fun registerRequestWithEmergencyContactRoundTrip() {
        val req = RegisterRequest(
            accountType = "elder",
            phoneE164 = "+916393125739",
            password = "StrongPassword123!",
            displayName = "Kusum",
            preferredName = "Kusum ji",
            dateOfBirth = "1952-05-14",
            preferredLanguage = "hi-IN",
            address = mapOf("city" to "Lucknow"),
            emergencyContact = EmergencyContactRegistrationInput(
                name = "Priya",
                relationship = "Daughter",
                phoneE164 = "+919811111111",
            ),
            healthInfo = HealthSummaryRegistrationInput(
                medicalConditions = listOf("Hypertension"),
                preferredHospitalName = "City Hospital",
            ),
            deviceId = "and_123",
        )
        val encoded = json.encodeToString(req)
        val decoded = json.decodeFromString<RegisterRequest>(encoded)
        assertEquals(req, decoded)
    }

    @Test
    fun googleAuthRequestSerializationRoundTrip() {
        val req = GoogleAuthRequest(
            idToken = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.payload.sig",
            deviceId = "and_123",
            accountType = "elder",
            emergencyContact = EmergencyContactRegistrationInput(
                name = "Priya",
                relationship = "Daughter",
                phoneE164 = "+919811111111",
            ),
        )
        val encoded = json.encodeToString(req)
        val decoded = json.decodeFromString<GoogleAuthRequest>(encoded)
        assertEquals(req, decoded)
    }
}
