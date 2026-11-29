package com.saathi.app.feature.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.CareContactCreateRequest
import com.saathi.app.core.network.CareContactDto
import com.saathi.app.core.network.CareContactPatchRequest
import com.saathi.app.core.network.ElderProfileBundleResponse
import com.saathi.app.core.network.ElderSetupRequest
import com.saathi.app.core.network.EmergencyContactRegistrationInput
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.feature.auth.normalizeIdentifierInput
import com.saathi.app.feature.contacts.AddCareContactDialog
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import javax.inject.Inject

data class SetupSaathiUiState(
    val isInitialLoading: Boolean = true,
    val isSaving: Boolean = false,
    val loadedProfile: ElderProfileBundleResponse? = null,
    val careContacts: List<CareContactDto> = emptyList(),
    val errorMessage: String? = null,
    val successMessage: String? = null,
)

@HiltViewModel
class SetupSaathiViewModel @Inject constructor(
    private val apiService: SaathiApiService,
    private val sessionStore: SessionStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SetupSaathiUiState())
    val uiState: StateFlow<SetupSaathiUiState> = _uiState

    init {
        loadProfile()
    }

    fun loadProfile() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isInitialLoading = true, errorMessage = null)
            val elderId = sessionStore.sessionFlow.first().activeElderId
            val contacts = if (!elderId.isNullOrBlank()) {
                runCatching { apiService.listCareContacts(elderId).items }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            runCatching { apiService.getElderProfileBundle() }
                .onSuccess { bundle ->
                    _uiState.value = SetupSaathiUiState(
                        isInitialLoading = false,
                        loadedProfile = bundle,
                        careContacts = contacts,
                    )
                }
                .onFailure {
                    _uiState.value = SetupSaathiUiState(
                        isInitialLoading = false,
                        careContacts = contacts,
                    )
                }
        }
    }

    fun addExtraContact(
        name: String,
        relationship: String,
        phoneE164: String,
        isPrimary: Boolean,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            val nextPriority = ((_uiState.value.careContacts.maxOfOrNull { it.priority } ?: 0) + 1)
                .coerceIn(1, 20)
            runCatching {
                apiService.createCareContact(
                    elderId = elderId,
                    request = CareContactCreateRequest(
                        name = name,
                        relationship = relationship,
                        phoneE164 = phoneE164,
                        priority = nextPriority,
                        isPrimary = isPrimary,
                        isEmergencyContact = true,
                    ),
                )
            }.onSuccess {
                loadProfile()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    errorMessage = "Could not add contact: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun deleteExtraContact(contactId: String) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching { apiService.deleteCareContact(elderId, contactId) }
                .onSuccess { loadProfile() }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Could not remove contact: ${e.message}",
                    )
                }
        }
    }

    fun updateExtraContact(
        contactId: String,
        name: String,
        relationship: String,
        phoneE164: String,
        isPrimary: Boolean,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching {
                apiService.updateCareContact(
                    elderId = elderId,
                    contactId = contactId,
                    request = CareContactPatchRequest(
                        name = name,
                        relationship = relationship,
                        phoneE164 = phoneE164,
                        isPrimary = isPrimary,
                    ),
                )
            }.onSuccess {
                loadProfile()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    errorMessage = "Could not update contact: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun submitSetup(
        displayName: String,
        ageText: String,
        preferredName: String,
        education: String,
        preferredLanguage: String,
        livingSituation: String,
        city: String,
        conditionsCsv: String,
        allergiesCsv: String,
        preferredHospital: String,
        healthNotes: String,
        interestsCsv: String,
        emergencyName: String,
        emergencyRelationship: String,
        emergencyPhone: String,
        allowAiVoiceCalls: Boolean,
        onCompleted: () -> Unit,
    ) {
        if (displayName.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Please enter your full name.")
            return
        }
        val age = ageText.trim().toIntOrNull()
        if (age == null || age !in 1..120) {
            _uiState.value = _uiState.value.copy(errorMessage = "Please enter a valid age (1-120).")
            return
        }
        val normalizedPhone = normalizeIdentifierInput(emergencyPhone)
        if (emergencyName.isBlank() || emergencyRelationship.isBlank() || normalizedPhone.isBlank()) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Please fill in emergency contact name, relationship, and phone number."
            )
            return
        }

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, errorMessage = null, successMessage = null)
            try {
                val conditions = conditionsCsv.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals("None", ignoreCase = true) }
                val allergies = allergiesCsv.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val interests = interestsCsv.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                val res = apiService.completeElderSetup(
                    ElderSetupRequest(
                        displayName = displayName.trim(),
                        age = age,
                        education = education.trim().ifEmpty { null },
                        preferredName = preferredName.trim().ifEmpty { null },
                        preferredLanguage = preferredLanguage,
                        city = city.trim().ifEmpty { null },
                        livingSituation = livingSituation.trim().ifEmpty { null },
                        medicalConditions = conditions,
                        allergies = allergies,
                        preferredHospitalName = preferredHospital.trim().ifEmpty { null },
                        healthNotes = healthNotes.trim().ifEmpty { null },
                        interests = interests,
                        emergencyContact = EmergencyContactRegistrationInput(
                            name = emergencyName.trim(),
                            relationship = emergencyRelationship.trim(),
                            phoneE164 = normalizedPhone,
                        ),
                        allowAiVoiceCalls = allowAiVoiceCalls,
                    )
                )
                sessionStore.markSetupCompleted(res.preferredLanguage, res.displayName)
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    successMessage = "Profile updated successfully.",
                )
                onCompleted()
            } catch (e: Exception) {
                val msg = if (e is HttpException) {
                    val raw = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                    val parsed = raw?.let {
                        runCatching {
                            Json.parseToJsonElement(it)
                                .jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                        }.getOrNull()
                    }
                    parsed ?: e.message()
                } else {
                    e.message
                }
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    errorMessage = msg ?: "Failed to save profile",
                )
            }
        }
    }

    fun signOut() {
        viewModelScope.launch { sessionStore.clear() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupSaathiScreen(
    onSetupCompleted: () -> Unit,
    isEditingExisting: Boolean = false,
    onCancel: (() -> Unit)? = null,
    viewModel: SetupSaathiViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var hydrated by remember { mutableStateOf(false) }
    var displayName by remember { mutableStateOf("") }
    var ageText by remember { mutableStateOf("") }
    var preferredName by remember { mutableStateOf("") }
    var education by remember { mutableStateOf("Graduate") }
    var preferredLanguage by remember { mutableStateOf("hi-IN") }
    var livingSituation by remember { mutableStateOf("With family") }
    var city by remember { mutableStateOf("") }
    var conditionsCsv by remember { mutableStateOf("") }
    var allergiesCsv by remember { mutableStateOf("") }
    var preferredHospital by remember { mutableStateOf("") }
    var healthNotes by remember { mutableStateOf("") }
    var interestsCsv by remember { mutableStateOf("") }
    var emergencyName by remember { mutableStateOf("") }
    var emergencyRelationship by remember { mutableStateOf("Daughter") }
    var emergencyPhone by remember { mutableStateOf("") }
    var allowAiVoiceCalls by remember { mutableStateOf(true) }
    var showAddExtraContact by remember { mutableStateOf(false) }
    var editingExtraContact by remember { mutableStateOf<CareContactDto?>(null) }
    var isSavingExtraContact by remember { mutableStateOf(false) }

    if (showAddExtraContact || editingExtraContact != null) {
        val targetContact = editingExtraContact
        AddCareContactDialog(
            isSaving = isSavingExtraContact,
            initialName = targetContact?.name.orEmpty(),
            initialRelationship = targetContact?.relationship.orEmpty(),
            initialPhone = targetContact?.phoneE164.orEmpty(),
            initialIsPrimary = targetContact?.isPrimary ?: false,
            isEditing = targetContact != null,
            onDismiss = {
                showAddExtraContact = false
                editingExtraContact = null
            },
            onSave = { name, rel, phone, isPrimary ->
                isSavingExtraContact = true
                if (targetContact != null) {
                    viewModel.updateExtraContact(targetContact.id, name, rel, phone, isPrimary) {
                        isSavingExtraContact = false
                        editingExtraContact = null
                    }
                } else {
                    viewModel.addExtraContact(name, rel, phone, isPrimary) {
                        isSavingExtraContact = false
                        showAddExtraContact = false
                    }
                }
            },
        )
    }

    LaunchedEffect(state.loadedProfile) {
        val loaded = state.loadedProfile
        if (loaded != null && !hydrated) {
            hydrated = true
            displayName = loaded.displayName
            ageText = loaded.age?.toString() ?: ""
            preferredName = loaded.preferredName ?: ""
            education = loaded.education ?: "Graduate"
            preferredLanguage = loaded.preferredLanguage
            livingSituation = loaded.livingSituation ?: "With family"
            city = loaded.city ?: ""
            conditionsCsv = loaded.medicalConditions.joinToString(", ")
            allergiesCsv = loaded.allergies.joinToString(", ")
            preferredHospital = loaded.preferredHospitalName ?: ""
            healthNotes = loaded.healthNotes ?: ""
            interestsCsv = loaded.interests.joinToString(", ")
            emergencyName = loaded.emergencyContact?.name ?: ""
            emergencyRelationship = loaded.emergencyContact?.relationship ?: "Daughter"
            emergencyPhone = loaded.emergencyContact?.phoneE164 ?: ""
            allowAiVoiceCalls = loaded.allowAiVoiceCalls || !isEditingExisting
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(SaathiMetrics.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            if (isEditingExisting) "My Profile" else "Step 2 of 2: Set Up Saathi",
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            if (isEditingExisting) {
                "View and update your personal details, health conditions, and emergency contact."
            } else {
                "Tell Saathi about yourself so it can care for you naturally and alert the right person in emergencies."
            },
            style = MaterialTheme.typography.bodyLarge,
        )

        if (state.isInitialLoading) {
            Text("Loading your details...", style = MaterialTheme.typography.bodyLarge)
        }

        state.loadedProfile?.let { prof ->
            val contactLine = listOfNotNull(prof.phoneE164, prof.email).joinToString(" • ")
            if (contactLine.isNotBlank()) {
                Text(
                    "Account: $contactLine",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Personal Details", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Full Name *") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ageText,
                    onValueChange = { ageText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Age *") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = preferredName,
                    onValueChange = { preferredName = it },
                    label = { Text("What should Saathi call you? (e.g. Amma, Dadaji)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Education", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Primary", "High School", "Graduate", "Post-Graduate", "Other").forEach { edu ->
                        FilterChip(
                            selected = education == edu,
                            onClick = { education = edu },
                            label = { Text(edu) },
                        )
                    }
                }
                Text("Preferred Language", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Hindi" to "hi-IN",
                        "English" to "en-IN",
                        "Bhojpuri" to "bho-IN",
                        "Marathi" to "mr-IN",
                        "Tamil" to "ta-IN",
                    ).forEach { (label, code) ->
                        FilterChip(
                            selected = preferredLanguage == code,
                            onClick = { preferredLanguage = code },
                            label = { Text(label) },
                        )
                    }
                }
                Text("Living Situation", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("With family", "With spouse", "Living alone").forEach { option ->
                        FilterChip(
                            selected = livingSituation == option,
                            onClick = { livingSituation = option },
                            label = { Text(option) },
                        )
                    }
                }
                OutlinedTextField(
                    value = city,
                    onValueChange = { city = it },
                    label = { Text("City / Area (Optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Health Conditions (If Any)", style = MaterialTheme.typography.titleLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Diabetes", "Blood Pressure", "Heart Care", "Arthritis").forEach { cond ->
                        val selected = conditionsCsv.split(",").any { it.trim().equals(cond, ignoreCase = true) }
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val current = conditionsCsv.split(",")
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .toMutableList()
                                if (selected) {
                                    current.removeAll { it.equals(cond, ignoreCase = true) }
                                } else {
                                    current.add(cond)
                                }
                                conditionsCsv = current.joinToString(", ")
                            },
                            label = { Text(cond) },
                        )
                    }
                }
                OutlinedTextField(
                    value = conditionsCsv,
                    onValueChange = { conditionsCsv = it },
                    label = { Text("Medical Conditions (comma-separated, optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = allergiesCsv,
                    onValueChange = { allergiesCsv = it },
                    label = { Text("Allergies (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = preferredHospital,
                    onValueChange = { preferredHospital = it },
                    label = { Text("Preferred Hospital (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = healthNotes,
                    onValueChange = { healthNotes = it },
                    label = { Text("Regular Medicines / Care Notes (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Primary Emergency Contact *", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = emergencyName,
                    onValueChange = { emergencyName = it },
                    label = { Text("Emergency Contact Name *") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = emergencyRelationship,
                    onValueChange = { emergencyRelationship = it },
                    label = { Text("Relationship * (e.g. Daughter, Son)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = emergencyPhone,
                    onValueChange = { emergencyPhone = it },
                    label = { Text("Emergency Phone *") },
                    supportingText = { Text("10-digit mobile or +country code (e.g. 9811111111)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (isEditingExisting) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "All Saved Emergency Contacts (${state.careContacts.size})",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    state.careContacts.forEach { contact ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${contact.name} (${contact.relationship})" +
                                        if (contact.isPrimary) " ★ Primary" else "",
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    "${contact.phoneE164} • Priority ${contact.priority}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { editingExtraContact = contact }) {
                                Text("Edit")
                            }
                            if (state.careContacts.size > 1) {
                                TextButton(onClick = { viewModel.deleteExtraContact(contact.id) }) {
                                    Text("Remove", color = MaterialTheme.colorScheme.error)
                                }
                            } else {
                                Text(
                                    "Required",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { showAddExtraContact = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Add Another Emergency Contact")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Interests & Voice Permission", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = interestsCsv,
                    onValueChange = { interestsCsv = it },
                    label = { Text("Interests / Hobbies (e.g. Music, Gardening)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "Allow Saathi AI voice calls & emergency transfer",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = allowAiVoiceCalls,
                        onCheckedChange = { allowAiVoiceCalls = it },
                    )
                }
            }
        }

        state.errorMessage?.let { msg ->
            Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
        }
        state.successMessage?.let { msg ->
            Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
        }

        Button(
            onClick = {
                viewModel.submitSetup(
                    displayName = displayName,
                    ageText = ageText,
                    preferredName = preferredName,
                    education = education,
                    preferredLanguage = preferredLanguage,
                    livingSituation = livingSituation,
                    city = city,
                    conditionsCsv = conditionsCsv,
                    allergiesCsv = allergiesCsv,
                    preferredHospital = preferredHospital,
                    healthNotes = healthNotes,
                    interestsCsv = interestsCsv,
                    emergencyName = emergencyName,
                    emergencyRelationship = emergencyRelationship,
                    emergencyPhone = emergencyPhone,
                    allowAiVoiceCalls = allowAiVoiceCalls,
                    onCompleted = onSetupCompleted,
                )
            },
            enabled = !state.isSaving && !state.isInitialLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(SaathiMetrics.MinTouchTarget),
        ) {
            Text(
                when {
                    state.isSaving -> "Saving..."
                    isEditingExisting -> "Save Profile Changes"
                    else -> "Complete Setup & Start Saathi"
                }
            )
        }

        if (isEditingExisting && onCancel != null) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SaathiMetrics.MinTouchTarget),
            ) {
                Text("Back")
            }
        } else {
            OutlinedButton(
                onClick = { viewModel.signOut() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SaathiMetrics.MinTouchTarget),
            ) {
                Text("Sign Out")
            }
        }
    }
}
