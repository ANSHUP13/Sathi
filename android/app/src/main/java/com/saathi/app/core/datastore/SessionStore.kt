package com.saathi.app.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "saathi_session")

data class UserSession(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val userId: String? = null,
    val activeElderId: String? = null,
    val accountType: String = "elder",
    val displayName: String = "",
    val preferredLanguage: String = "hi-IN",
    val setupCompleted: Boolean = true,
    val fontScale: Float = 1.0f,
    val deviceId: String = "",
)

@Singleton
class SessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val ACCESS_TOKEN = stringPreferencesKey("access_token")
        val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        val USER_ID = stringPreferencesKey("user_id")
        val ACTIVE_ELDER_ID = stringPreferencesKey("active_elder_id")
        val ACCOUNT_TYPE = stringPreferencesKey("account_type")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        val SETUP_COMPLETED = booleanPreferencesKey("setup_completed")
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val DEVICE_ID = stringPreferencesKey("device_id")
    }

    val sessionFlow: Flow<UserSession> = context.dataStore.data.map { prefs ->
        UserSession(
            accessToken = prefs[Keys.ACCESS_TOKEN],
            refreshToken = prefs[Keys.REFRESH_TOKEN],
            userId = prefs[Keys.USER_ID],
            activeElderId = prefs[Keys.ACTIVE_ELDER_ID],
            accountType = prefs[Keys.ACCOUNT_TYPE] ?: "elder",
            displayName = prefs[Keys.DISPLAY_NAME] ?: "",
            preferredLanguage = prefs[Keys.PREFERRED_LANGUAGE] ?: "hi-IN",
            setupCompleted = prefs[Keys.SETUP_COMPLETED] ?: true,
            fontScale = prefs[Keys.FONT_SCALE] ?: 1.0f,
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
        )
    }

    suspend fun getOrCreateDeviceId(): String {
        val current = context.dataStore.data.first()[Keys.DEVICE_ID]
        if (!current.isNullOrBlank()) return current
        val created = "and_${UUID.randomUUID()}"
        context.dataStore.edit { it[Keys.DEVICE_ID] = created }
        return created
    }

    suspend fun saveAuth(
        accessToken: String,
        refreshToken: String,
        userId: String,
        accountType: String,
        displayName: String,
        preferredLanguage: String,
        setupCompleted: Boolean = true,
        activeElderId: String = userId,
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ACCESS_TOKEN] = accessToken
            prefs[Keys.REFRESH_TOKEN] = refreshToken
            prefs[Keys.USER_ID] = userId
            prefs[Keys.ACTIVE_ELDER_ID] = activeElderId
            prefs[Keys.ACCOUNT_TYPE] = accountType
            prefs[Keys.DISPLAY_NAME] = displayName
            prefs[Keys.PREFERRED_LANGUAGE] = preferredLanguage
            prefs[Keys.SETUP_COMPLETED] = setupCompleted
        }
    }

    suspend fun markSetupCompleted(preferredLanguage: String, displayName: String? = null) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SETUP_COMPLETED] = true
            prefs[Keys.PREFERRED_LANGUAGE] = preferredLanguage
            if (!displayName.isNullOrBlank()) {
                prefs[Keys.DISPLAY_NAME] = displayName
            }
        }
    }

    suspend fun updateFontScale(scale: Float) {
        context.dataStore.edit { it[Keys.FONT_SCALE] = scale.coerceIn(1.0f, 2.0f) }
    }

    suspend fun updateLanguage(language: String) {
        context.dataStore.edit { it[Keys.PREFERRED_LANGUAGE] = language }
    }

    suspend fun updateActiveElderId(elderId: String) {
        context.dataStore.edit { it[Keys.ACTIVE_ELDER_ID] = elderId }
    }

    suspend fun clear() {
        context.dataStore.edit { prefs ->
            val devId = prefs[Keys.DEVICE_ID]
            prefs.clear()
            if (devId != null) prefs[Keys.DEVICE_ID] = devId
        }
    }
}
