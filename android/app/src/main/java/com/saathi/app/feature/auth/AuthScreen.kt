package com.saathi.app.feature.auth

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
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
import com.saathi.app.core.network.LinkElderRequest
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
        preferredLanguage: String = "hi-IN",
        elderContactToLink: String = "",
        caretakerRelationship: String = "Family",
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
                    preferredLanguage = preferredLanguage,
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
                // For caretakers: link entered elder if provided, otherwise resolve existing linked elder
                if (res.user.accountType == "caretaker") {
                    val elderContact = normalizeIdentifierInput(elderContactToLink)
                    if (elderContact.isNotBlank()) {
                        runCatching {
                            val linked = apiService.linkElder(
                                LinkElderRequest(
                                    elderContact = elderContact,
                                    relationship = caretakerRelationship.trim().ifBlank { "Family" },
                                )
                            )
                            sessionStore.updateActiveElderId(linked.elderUserId)
                        }.onFailure {
                            resolveLinkedElder()
                        }
                    } else {
                        resolveLinkedElder()
                    }
                }
                _uiState.value = AuthUiState()
            } catch (e: Exception) {
                _uiState.value = AuthUiState(errorMessage = extractApiError(e, "Registration failed"))
            }
        }
    }

    fun authenticateWithGoogle(
        idToken: String,
        accountType: String,
        displayName: String?,
        elderContactToLink: String = "",
        caretakerRelationship: String = "Family",
    ) {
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
                // For caretakers: link entered elder if provided, otherwise resolve existing linked elder
                if (res.user.accountType == "caretaker") {
                    val elderContact = normalizeIdentifierInput(elderContactToLink)
                    if (elderContact.isNotBlank()) {
                        runCatching {
                            val linked = apiService.linkElder(
                                LinkElderRequest(
                                    elderContact = elderContact,
                                    relationship = caretakerRelationship.trim().ifBlank { "Family" },
                                )
                            )
                            sessionStore.updateActiveElderId(linked.elderUserId)
                        }.onFailure {
                            resolveLinkedElder()
                        }
                    } else {
                        resolveLinkedElder()
                    }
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

@OptIn(ExperimentalLayoutApi::class)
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
    var preferredLanguage by remember { mutableStateOf("hi-IN") }
    var elderContactToLink by remember { mutableStateOf("") }
    var caretakerRelationship by remember { mutableStateOf("Son") }

    Box(modifier = Modifier.fillMaxSize()) {
        // Gradient hero background
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                            MaterialTheme.colorScheme.primaryContainer,
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            // Hero header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SaathiMetrics.ScreenPadding)
                    .padding(top = 60.dp, bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Logo circle
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(44.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "साथी  Saathi",
                    style = MaterialTheme.typography.headlineLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Your caring AI companion",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }

            // Card panel
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(SaathiMetrics.ScreenPadding),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Spacer(Modifier.height(4.dp))

                    Text(
                        when {
                            !isRegisterMode -> "Welcome back 🙏"
                            accountType == "caretaker" -> "Family / Caretaker Sign Up"
                            else -> "Elder Account Sign Up"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        when {
                            !isRegisterMode -> "Sign in to continue"
                            accountType == "caretaker" -> "Create your care account & optionally link your elder right away"
                            else -> "Step 1 of 2: Basic details (next: health & emergency contact)"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (isRegisterMode) {
                        // Role picker
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AccountTypeCard(
                                selected = accountType == "elder",
                                onClick = { accountType = "elder" },
                                emoji = "👴",
                                label = "Elder",
                                subtitle = "I need care",
                                modifier = Modifier.weight(1f),
                            )
                            AccountTypeCard(
                                selected = accountType == "caretaker",
                                onClick = { accountType = "caretaker" },
                                emoji = "🤝",
                                label = "Caretaker",
                                subtitle = "I provide care",
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // One-tap Google Sign-In / Sign-Up BEFORE manual form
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
                                        elderContactToLink = elderContactToLink,
                                        caretakerRelationship = caretakerRelationship,
                                    )
                                } else {
                                    viewModel.setError(
                                        token.exceptionOrNull()?.message ?: "Google Sign-In was cancelled."
                                    )
                                }
                            }
                        },
                        enabled = !state.isLoading,
                        shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.MinTouchTarget),
                    ) {
                        Text(
                            when {
                                !isRegisterMode -> "Continue with Google"
                                accountType == "caretaker" -> "Sign Up as Caretaker with Google"
                                else -> "Sign Up as Elder with Google"
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            if (isRegisterMode) "or register with phone / email" else "or sign in with phone / email",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    if (isRegisterMode) {
                        OutlinedTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = {
                                Text(
                                    if (accountType == "caretaker") "Your Full Name *" else "Elder's Full Name *"
                                )
                            },
                            leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                            shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }

                    OutlinedTextField(
                        value = identifier,
                        onValueChange = { identifier = it },
                        label = {
                            Text(
                                if (isRegisterMode && accountType == "caretaker") {
                                    "Your Phone or Email *"
                                } else {
                                    "Phone or Email *"
                                }
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.Phone, contentDescription = null) },
                        supportingText = { Text("10-digit number (e.g. 9876543210) or email") },
                        shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password *") },
                        leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        supportingText = if (isRegisterMode) {
                            { Text("Minimum 8 characters") }
                        } else {
                            null
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )

                    if (isRegisterMode && accountType == "elder") {
                        Text(
                            "Preferred Language for Saathi",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                "hi-IN" to "Hindi",
                                "en-IN" to "English",
                                "mr-IN" to "Marathi",
                                "ta-IN" to "Tamil",
                                "bn-IN" to "Bengali",
                            ).forEach { (code, label) ->
                                FilterChip(
                                    selected = preferredLanguage == code,
                                    onClick = { preferredLanguage = code },
                                    label = { Text(label) },
                                )
                            }
                        }
                    } else if (isRegisterMode && accountType == "caretaker") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    "🤝 Link Your Elder (Optional)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Text(
                                    "Your relationship to the elder",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("Son", "Daughter", "Spouse", "Grandchild", "Caregiver").forEach { rel ->
                                        FilterChip(
                                            selected = caretakerRelationship == rel,
                                            onClick = { caretakerRelationship = rel },
                                            label = { Text(rel) },
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = elderContactToLink,
                                    onValueChange = { elderContactToLink = it },
                                    label = { Text("Elder's Phone or Email (Optional)") },
                                    leadingIcon = { Icon(Icons.Rounded.Phone, contentDescription = null) },
                                    supportingText = { Text("If your elder already has an account, enter their phone/email to link now") },
                                    shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                )
                            }
                        }
                    }

                    state.errorMessage?.let { msg ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (isRegisterMode) {
                                viewModel.registerBasic(
                                    accountType = accountType,
                                    displayName = displayName,
                                    phoneOrEmail = identifier,
                                    password = password,
                                    preferredLanguage = preferredLanguage,
                                    elderContactToLink = elderContactToLink,
                                    caretakerRelationship = caretakerRelationship,
                                )
                            } else {
                                viewModel.login(identifier, password)
                            }
                        },
                        enabled = !state.isLoading,
                        shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.MinTouchTarget),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                        ),
                    ) {
                        if (state.isLoading) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                if (isRegisterMode) "Create Account  →" else "Sign In  →",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }

                    TextButton(
                        onClick = { isRegisterMode = !isRegisterMode },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (isRegisterMode) "Already have an account? Sign In"
                            else "New to Saathi? Create Account",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun AccountTypeCard(
    selected: Boolean,
    onClick: () -> Unit,
    emoji: String,
    label: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val bgColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = androidx.compose.foundation.BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = borderColor,
        ),
        tonalElevation = if (selected) 2.dp else 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(emoji, style = MaterialTheme.typography.headlineMedium)
            Text(label, style = MaterialTheme.typography.titleSmall, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
