package com.saathi.app.feature.auth

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.saathi.app.BuildConfig
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.GoogleAuthRequest
import com.saathi.app.core.network.LoginRequest
import com.saathi.app.core.network.RegisterRequest
import com.saathi.app.core.network.SaathiApiService
import android.util.Log
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import javax.inject.Inject

data class AuthUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

internal fun normalizeIdentifierInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.contains("@") || trimmed.startsWith("+")) return trimmed
    val digitsOnly = trimmed.filter { it.isDigit() }
    return if (digitsOnly.length == 10 && digitsOnly.length == trimmed.length) {
        "+91$digitsOnly"
    } else {
        trimmed
    }
}

@HiltViewModel
class AuthViewModel @Inject constructor(
    private val apiService: SaathiApiService,
    private val sessionStore: SessionStore,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState

    fun setError(message: String) {
        _uiState.value = AuthUiState(errorMessage = message)
    }

    fun login(identifier: String, password: String) {
        val normalized = normalizeIdentifierInput(identifier)
        if (normalized.isBlank() || password.isBlank()) {
            _uiState.value = AuthUiState(errorMessage = "Enter your phone/email and password.")
            return
        }
        viewModelScope.launch {
            _uiState.value = AuthUiState(isLoading = true)
            try {
                val deviceId = sessionStore.getOrCreateDeviceId()
                val res = apiService.login(LoginRequest(normalized, password, deviceId))
                sessionStore.saveAuth(
                    accessToken = res.accessToken,
                    refreshToken = res.refreshToken,
                    userId = res.user.id,
                    accountType = res.user.accountType,
                    displayName = res.user.displayName,
                    preferredLanguage = res.user.preferredLanguage,
                    setupCompleted = res.user.setupCompleted || res.user.accountType != "elder",
                )
                // For caretakers: resolve the linked elder and update activeElderId
                if (res.user.accountType == "caretaker") {
                    resolveLinkedElder()
                }
                _uiState.value = AuthUiState()
            } catch (e: Exception) {
                _uiState.value = AuthUiState(errorMessage = extractApiError(e, "Login failed"))
            }
        }
    }

    fun registerBasic(
        accountType: String,
        displayName: String,
        phoneOrEmail: String,
        password: String,
    ) {
        if (displayName.isBlank() || phoneOrEmail.isBlank() || password.length < 8) {
            _uiState.value = AuthUiState(
                errorMessage = "Enter your name, phone/email, and an 8+ character password."
            )
            return
        }
        viewModelScope.launch {
            _uiState.value = AuthUiState(isLoading = true)
            try {
                val deviceId = sessionStore.getOrCreateDeviceId()
                val normalized = normalizeIdentifierInput(phoneOrEmail)
                val req = RegisterRequest(
                    accountType = accountType,
                    phoneE164 = if (normalized.contains("@")) null else normalized,
                    email = if (normalized.contains("@")) normalized else null,
                    password = password,
                    displayName = displayName.trim(),
                    deviceId = deviceId,
                )
                val res = apiService.register(req)
                sessionStore.saveAuth(
                    accessToken = res.accessToken,
                    refreshToken = res.refreshToken,
                    userId = res.user.id,
                    accountType = res.user.accountType,
                    displayName = res.user.displayName,
                    preferredLanguage = res.user.preferredLanguage,
                    setupCompleted = res.user.setupCompleted || res.user.accountType != "elder",
                )
                // For caretakers: resolve the linked elder and update activeElderId
                if (res.user.accountType == "caretaker") {
                    resolveLinkedElder()
                }
                _uiState.value = AuthUiState()
            } catch (e: Exception) {
                _uiState.value = AuthUiState(errorMessage = extractApiError(e, "Registration failed"))
            }
        }
    }

    fun authenticateWithGoogle(idToken: String, accountType: String, displayName: String?) {
        viewModelScope.launch {
            _uiState.value = AuthUiState(isLoading = true)
            try {
                val deviceId = sessionStore.getOrCreateDeviceId()
                val req = GoogleAuthRequest(
                    idToken = idToken,
                    deviceId = deviceId,
                    accountType = accountType,
                    displayName = displayName?.trim()?.ifEmpty { null },
                )
                val res = apiService.googleAuth(req)
                sessionStore.saveAuth(
                    accessToken = res.accessToken,
                    refreshToken = res.refreshToken,
                    userId = res.user.id,
                    accountType = res.user.accountType,
                    displayName = res.user.displayName,
                    preferredLanguage = res.user.preferredLanguage,
                    setupCompleted = res.user.setupCompleted || res.user.accountType != "elder",
                )
                // For caretakers: resolve the linked elder and update activeElderId
                if (res.user.accountType == "caretaker") {
                    resolveLinkedElder()
                }
                _uiState.value = AuthUiState()
            } catch (e: Exception) {
                _uiState.value = AuthUiState(
                    errorMessage = extractApiError(e, "Google Sign-In failed")
                )
            }
        }
    }

    private fun extractApiError(e: Exception, fallback: String): String {
        if (e is HttpException) {
            val raw = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            if (!raw.isNullOrBlank()) {
                val parsed = runCatching {
                    Json.parseToJsonElement(raw)
                        .jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                }.getOrNull()
                if (!parsed.isNullOrBlank()) return parsed
            }
        }
        return e.message ?: fallback
    }

    // After caretaker login: fetch active linked elders (or pending invitations) to find linked elder ID
    private suspend fun resolveLinkedElder() {
        runCatching {
            val linked = apiService.listLinkedElders().items
            if (linked.isNotEmpty()) {
                sessionStore.updateActiveElderId(linked.first().elderUserId)
                Log.d("AuthViewModel", "Caretaker linked to elder ${linked.first().elderUserId}")
                return
            }
            val invitations = apiService.listCareNetworkInvitations().items
            val firstInv = invitations.firstOrNull()
            if (firstInv != null) {
                sessionStore.updateActiveElderId(firstInv.elderUserId)
                Log.d("AuthViewModel", "Caretaker fallback elder ${firstInv.elderUserId}")
            }
        }.onFailure { e ->
            Log.w("AuthViewModel", "Could not resolve linked elder: ${e.message}")
        }
    }
}

@Composable
fun AuthScreen(viewModel: AuthViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isRegisterMode by remember { mutableStateOf(false) }
    var accountType by remember { mutableStateOf("elder") }
    var displayName by remember { mutableStateOf("") }
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(SaathiMetrics.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text("Saathi (साथी)", style = MaterialTheme.typography.headlineMedium)
        Text(
            if (isRegisterMode) "Step 1 of 2: Basic Sign Up" else "Sign in to continue",
            style = MaterialTheme.typography.bodyLarge,
        )

        if (isRegisterMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(
                    selected = accountType == "elder",
                    onClick = { accountType = "elder" },
                    label = { Text("Elder") },
                )
                FilterChip(
                    selected = accountType == "caretaker",
                    onClick = { accountType = "caretaker" },
                    label = { Text("Family / Caretaker") },
                )
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("Full Name *") },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OutlinedTextField(
            value = identifier,
            onValueChange = { identifier = it },
            label = { Text("Phone or Email *") },
            supportingText = { Text("10-digit Indian mobile or email (e.g. 9876543210)") },
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password *") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )

        state.errorMessage?.let { msg ->
            Text(msg, color = MaterialTheme.colorScheme.error)
        }

        Button(
            onClick = {
                if (isRegisterMode) {
                    viewModel.registerBasic(accountType, displayName, identifier, password)
                } else {
                    viewModel.login(identifier, password)
                }
            },
            enabled = !state.isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(SaathiMetrics.MinTouchTarget),
        ) {
            Text(if (isRegisterMode) "Create Account & Continue" else "Sign In")
        }

        OutlinedButton(
            onClick = {
                if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isBlank()) {
                    viewModel.setError("Google Sign-In is not configured. Set GOOGLE_WEB_CLIENT_ID.")
                    return@OutlinedButton
                }
                scope.launch {
                    val token = requestGoogleIdToken(context, BuildConfig.GOOGLE_WEB_CLIENT_ID)
                    if (token.isSuccess) {
                        viewModel.authenticateWithGoogle(
                            idToken = token.getOrThrow(),
                            accountType = if (isRegisterMode) accountType else "elder",
                            displayName = if (isRegisterMode) displayName else null,
                        )
                    } else {
                        viewModel.setError(
                            token.exceptionOrNull()?.message ?: "Google Sign-In was cancelled."
                        )
                    }
                }
            },
            enabled = !state.isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(SaathiMetrics.MinTouchTarget),
        ) {
            Text(if (isRegisterMode) "Sign Up with Google" else "Continue with Google")
        }

        TextButton(
            onClick = { isRegisterMode = !isRegisterMode },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (isRegisterMode) "Already have an account? Sign In"
                else "New to Saathi? Create Account"
            )
        }
    }
}

private suspend fun requestGoogleIdToken(
    context: Context,
    serverClientId: String,
): Result<String> = runCatching {
    val credentialManager = CredentialManager.create(context)
    val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId).build()
    val signInRequest = GetCredentialRequest.Builder()
        .addCredentialOption(signInWithGoogleOption)
        .build()

    val result = try {
        credentialManager.getCredential(request = signInRequest, context = context)
    } catch (_: NoCredentialException) {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(serverClientId)
            .setAutoSelectEnabled(false)
            .build()
        val fallbackRequest = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        credentialManager.getCredential(request = fallbackRequest, context = context)
    }
    val credential = result.credential
    if (credential is CustomCredential &&
        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
        GoogleIdTokenCredential.createFrom(credential.data).idToken
    } else {
        throw IllegalStateException("Unexpected credential type returned by Google Sign-In.")
    }
}.recoverCatching { err ->
    if (err is GetCredentialException) {
        throw IllegalStateException("Google Sign-In (${err::class.simpleName}): ${err.message}", err)
    }
    throw err
}
