package com.saathi.app.feature.family_home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
import com.saathi.app.core.network.CareRelationshipDto
import com.saathi.app.core.network.ElderDetailsDto
import com.saathi.app.core.network.ElderDetailsPatchRequest
import com.saathi.app.core.network.EmergencyEventDto
import com.saathi.app.core.network.FamilyEngagementDto
import com.saathi.app.core.network.HealthReminderCreateRequest
import com.saathi.app.core.network.HealthReminderDto
import com.saathi.app.core.network.HealthReminderPatchRequest
import com.saathi.app.core.network.LinkElderRequest
import com.saathi.app.core.network.LinkedElderDto
import com.saathi.app.core.network.NotificationDto
import com.saathi.app.core.network.RoutineCreateRequest
import com.saathi.app.core.network.RoutineDto
import com.saathi.app.core.network.RoutinePatchRequest
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.UpdateLinkedElderRequest
import com.saathi.app.core.network.WellnessSummaryDto
import com.saathi.app.feature.contacts.AddCareContactDialog
import com.saathi.app.feature.reminders.AddReminderDialog
import com.saathi.app.feature.reminders.formatReminderSchedule
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class FamilyHomeUiState(
    val linkedElders: List<LinkedElderDto> = emptyList(),
    val selectedElderId: String? = null,
    val pendingInvitations: List<CareRelationshipDto> = emptyList(),
    val elderDetails: ElderDetailsDto? = null,
    val summary: WellnessSummaryDto? = null,
    val reminders: List<HealthReminderDto> = emptyList(),
    val routines: List<RoutineDto> = emptyList(),
    val emergencyEvents: List<EmergencyEventDto> = emptyList(),
    val careContacts: List<CareContactDto> = emptyList(),
    val missedReminderAlerts: List<NotificationDto> = emptyList(),
    val engagements: List<FamilyEngagementDto> = emptyList(),
    val note: String? = null,
    val statusMessage: String? = null,
)

@HiltViewModel
class FamilyHomeViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
) : ViewModel() {
    private val _uiState = MutableStateFlow(FamilyHomeUiState())
    val uiState: StateFlow<FamilyHomeUiState> = _uiState

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val session = sessionStore.sessionFlow.first()
            val linked = runCatching { apiService.listLinkedElders().items }.getOrDefault(emptyList())
            val invitations = runCatching { apiService.listCareNetworkInvitations().items }
                .getOrDefault(emptyList())

            val currentSelected = session.activeElderId
            val effectiveElderId = when {
                linked.any { it.elderUserId == currentSelected } -> currentSelected
                linked.isNotEmpty() -> {
                    sessionStore.updateActiveElderId(linked.first().elderUserId)
                    linked.first().elderUserId
                }
                else -> currentSelected
            }

            if (effectiveElderId.isNullOrBlank() || (linked.isEmpty() && effectiveElderId == session.userId)) {
                _uiState.value = FamilyHomeUiState(
                    linkedElders = linked,
                    selectedElderId = null,
                    pendingInvitations = invitations,
                    note = "No linked elders yet. Ask your elder to add your phone number in their Profile / Emergency Contact, or accept an invitation below.",
                )
                return@launch
            }

            loadForElder(
                elderId = effectiveElderId,
                linkedElders = linked,
                pendingInvitations = invitations,
            )
        }
    }

    fun selectElder(elderId: String) {
        viewModelScope.launch {
            sessionStore.updateActiveElderId(elderId)
            loadForElder(
                elderId = elderId,
                linkedElders = _uiState.value.linkedElders,
                pendingInvitations = _uiState.value.pendingInvitations,
            )
        }
    }

    private suspend fun loadForElder(
        elderId: String,
        linkedElders: List<LinkedElderDto>,
        pendingInvitations: List<CareRelationshipDto>,
    ) = coroutineScope {
        val detailsDef = async { runCatching { apiService.getElderDetails(elderId) }.getOrNull() }
        val summaryDef = async { runCatching { apiService.getWellnessSummary(elderId) }.getOrNull() }
        val remindersDef = async {
            runCatching { apiService.listHealthReminders(elderId).items }.getOrDefault(emptyList())
        }
        val routinesDef = async {
            runCatching { apiService.listRoutines(elderId).items }.getOrDefault(emptyList())
        }
        val emergencyDef = async {
            runCatching { apiService.listEmergencyEvents(elderId).items }.getOrDefault(emptyList())
        }
        val contactsDef = async {
            runCatching { apiService.listCareContacts(elderId).items }.getOrDefault(emptyList())
        }
        val alertsDef = async {
            runCatching {
                apiService.listNotifications(20).items.filter { it.notificationType == "missed_reminder" }
            }.getOrDefault(emptyList())
        }
        val engagementsDef = async {
            runCatching { apiService.listFamilyEngagement(elderId).items }.getOrDefault(emptyList())
        }

        val summary = summaryDef.await()
        val note = if (summary == null) {
            "Wellness summary is visible once elder grants family sharing consent."
        } else null
        _uiState.value = _uiState.value.copy(
            linkedElders = linkedElders,
            selectedElderId = elderId,
            pendingInvitations = pendingInvitations,
            elderDetails = detailsDef.await(),
            summary = summary,
            reminders = remindersDef.await(),
            routines = routinesDef.await(),
            emergencyEvents = emergencyDef.await(),
            careContacts = contactsDef.await(),
            missedReminderAlerts = alertsDef.await(),
            engagements = engagementsDef.await(),
            note = note,
        )
    }

    fun respondToInvitation(invitationId: String, accept: Boolean) {
        viewModelScope.launch {
            runCatching {
                if (accept) apiService.acceptCareInvitation(invitationId)
                else apiService.declineCareInvitation(invitationId)
            }.onSuccess { rel ->
                if (accept) {
                    sessionStore.updateActiveElderId(rel.elderUserId)
                }
                _uiState.value = _uiState.value.copy(
                    statusMessage = if (accept) "Invitation accepted! Linked to elder." else "Invitation declined.",
                )
                refresh()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not update invitation: ${e.message}",
                )
            }
        }
    }

    fun createReminderForElder(
        reminderType: String,
        title: String,
        description: String?,
        scheduledAtIso: String,
        frequency: String,
        targetElderId: String? = null,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = targetElderId ?: _uiState.value.selectedElderId ?: return@launch
            val elderName = _uiState.value.linkedElders
                .firstOrNull { it.elderUserId == elderId }
                ?.elderName ?: "elder"
            runCatching {
                apiService.createHealthReminder(
                    elderId = elderId,
                    request = HealthReminderCreateRequest(
                        reminderType = reminderType,
                        title = title,
                        description = description,
                        scheduledAt = scheduledAtIso,
                        frequency = frequency,
                        source = "caretaker",
                    ),
                )
            }.onSuccess { created ->
                _uiState.value = _uiState.value.copy(
                    reminders = if (elderId == _uiState.value.selectedElderId) {
                        _uiState.value.reminders + created
                    } else {
                        _uiState.value.reminders
                    },
                    statusMessage = "Reminder set for $elderName: ${created.title}",
                )
                if (elderId != _uiState.value.selectedElderId) {
                    selectElder(elderId)
                }
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not set reminder: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun markReminderDone(reminderId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching {
                apiService.completeHealthReminder(
                    elderId = elderId,
                    reminderId = reminderId,
                    idempotencyKey = "caretaker_done_$reminderId",
                )
            }.onSuccess { updated ->
                _uiState.value = _uiState.value.copy(
                    reminders = _uiState.value.reminders.map {
                        if (it.id == reminderId) updated else it
                    },
                    statusMessage = "Reminder marked as completed.",
                )
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not complete reminder: ${e.message}",
                )
            }
        }
    }

    fun updateElderDetails(
        patch: ElderDetailsPatchRequest,
        relationship: String? = null,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            val selectedRel = _uiState.value.linkedElders.firstOrNull { it.elderUserId == elderId }
            var hadError = false
            if (!relationship.isNullOrBlank() && selectedRel != null && relationship.trim() != selectedRel.relationship) {
                runCatching {
                    apiService.updateLinkedElder(
                        selectedRel.relationshipId,
                        UpdateLinkedElderRequest(relationship.trim()),
                    )
                }.onFailure { e ->
                    hadError = true
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not update relationship: ${e.message}",
                    )
                }
            }
            runCatching {
                apiService.updateElderDetails(elderId, patch)
            }.onSuccess { updated ->
                if (!hadError) {
                    _uiState.value = _uiState.value.copy(
                        elderDetails = updated,
                        statusMessage = "Elder details updated successfully.",
                    )
                }
                refresh()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not update elder details: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun triggerSaathiCheckinCall(targetElderId: String? = null) {
        viewModelScope.launch {
            val elderId = targetElderId ?: _uiState.value.selectedElderId ?: return@launch
            val elderName = _uiState.value.linkedElders
                .firstOrNull { it.elderUserId == elderId }
                ?.elderName ?: "elder"
            runCatching {
                apiService.triggerCall(elderId, "caretaker_call_${UUID.randomUUID()}")
            }.onSuccess { call ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Saathi check-in call sent to $elderName's phone (status: ${call.status}).",
                )
            }.onFailure { e ->
                val detail = if (e is retrofit2.HttpException && e.code() == 403) {
                    "$elderName hasn't enabled AI Voice Calls consent yet. Ask them to tap 'Talk to Saathi' once and allow AI Voice Calls."
                } else {
                    "Could not schedule call: ${e.message}"
                }
                _uiState.value = _uiState.value.copy(
                    statusMessage = detail,
                )
            }
        }
    }

    fun linkElderByContact(elderContact: String, relationship: String, onComplete: () -> Unit) {
        viewModelScope.launch {
            runCatching {
                apiService.linkElder(
                    LinkElderRequest(
                        elderContact = elderContact.trim(),
                        relationship = relationship.trim().ifBlank { "family" },
                    )
                )
            }.onSuccess { linked ->
                sessionStore.updateActiveElderId(linked.elderUserId)
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Linked to ${linked.elderName}!",
                )
                refresh()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not link elder: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun acknowledgeEmergency(eventId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching { apiService.acknowledgeEmergencyEvent(elderId, eventId) }
                .onSuccess { updated ->
                    _uiState.value = _uiState.value.copy(
                        emergencyEvents = _uiState.value.emergencyEvents.map {
                            if (it.id == eventId) updated else it
                        },
                        statusMessage = "Emergency alert acknowledged.",
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not acknowledge: ${e.message}",
                    )
                }
        }
    }

    fun resolveEmergency(eventId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching { apiService.resolveEmergencyEvent(elderId, eventId) }
                .onSuccess { updated ->
                    _uiState.value = _uiState.value.copy(
                        emergencyEvents = _uiState.value.emergencyEvents.map {
                            if (it.id == eventId) updated else it
                        },
                        statusMessage = "Emergency alert marked as resolved.",
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not resolve: ${e.message}",
                    )
                }
        }
    }

    fun createRoutineForElder(
        title: String,
        category: String,
        targetElderId: String?,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = targetElderId ?: _uiState.value.selectedElderId ?: return@launch
            val elderName = _uiState.value.linkedElders
                .firstOrNull { it.elderUserId == elderId }
                ?.elderName ?: "elder"
            runCatching {
                apiService.createRoutine(
                    elderId,
                    RoutineCreateRequest(title = title.trim(), category = category),
                )
            }.onSuccess { created ->
                _uiState.value = _uiState.value.copy(
                    routines = if (elderId == _uiState.value.selectedElderId) {
                        _uiState.value.routines + created
                    } else {
                        _uiState.value.routines
                    },
                    statusMessage = "Routine added for $elderName: ${created.title}",
                )
                if (elderId != _uiState.value.selectedElderId) {
                    selectElder(elderId)
                }
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not add routine: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun addCareContactForElder(
        name: String,
        relationship: String,
        phoneE164: String,
        isPrimary: Boolean,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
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
            }.onSuccess { created ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Emergency contact added: ${created.name}",
                )
                refresh()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not add contact: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun deleteCareContactForElder(contactId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching { apiService.deleteCareContact(elderId, contactId) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        careContacts = _uiState.value.careContacts.filterNot { it.id == contactId },
                        statusMessage = "Emergency contact removed.",
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not remove contact: ${e.message}",
                    )
                }
        }
    }

    fun updateReminderForElder(
        reminderId: String,
        reminderType: String,
        title: String,
        description: String?,
        scheduledAtIso: String,
        frequency: String,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching {
                apiService.updateHealthReminder(
                    elderId = elderId,
                    reminderId = reminderId,
                    request = HealthReminderPatchRequest(
                        reminderType = reminderType,
                        title = title,
                        description = description,
                        scheduledAt = scheduledAtIso,
                        frequency = frequency,
                    ),
                )
            }.onSuccess { updated ->
                _uiState.value = _uiState.value.copy(
                    reminders = _uiState.value.reminders.map {
                        if (it.id == reminderId) updated else it
                    },
                    statusMessage = "Reminder updated: ${updated.title}",
                )
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not update reminder: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun deleteReminderForElder(reminderId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching { apiService.deleteHealthReminder(elderId, reminderId) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        reminders = _uiState.value.reminders.filterNot { it.id == reminderId },
                        statusMessage = "Reminder deleted.",
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not delete reminder: ${e.message}",
                    )
                }
        }
    }

    fun updateRoutineForElder(routineId: String, title: String, onComplete: () -> Unit) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching {
                apiService.updateRoutine(elderId, routineId, RoutinePatchRequest(title = title.trim()))
            }.onSuccess { updated ->
                _uiState.value = _uiState.value.copy(
                    routines = _uiState.value.routines.map {
                        if (it.id == routineId) updated else it
                    },
                    statusMessage = "Routine updated: ${updated.title}",
                )
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not update routine: ${e.message}",
                )
            }
            onComplete()
        }
    }

    fun deleteRoutineForElder(routineId: String) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
            runCatching { apiService.deleteRoutine(elderId, routineId) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        routines = _uiState.value.routines.filterNot { it.id == routineId },
                        statusMessage = "Routine deleted.",
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Could not delete routine: ${e.message}",
                    )
                }
        }
    }

    fun updateCareContactForElder(
        contactId: String,
        name: String,
        relationship: String,
        phoneE164: String,
        isPrimary: Boolean,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = _uiState.value.selectedElderId ?: return@launch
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
            }.onSuccess { updated ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Contact updated: ${updated.name}",
                )
                refresh()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    statusMessage = "Could not update contact: ${e.message}",
                )
            }
            onComplete()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FamilyHomeScreen(
    onOpenConversations: () -> Unit,
    onSignOut: () -> Unit,
    viewModel: FamilyHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddReminder by remember { mutableStateOf(false) }
    var editingReminder by remember { mutableStateOf<HealthReminderDto?>(null) }
    var isSavingReminder by remember { mutableStateOf(false) }
    var showEditDetails by remember { mutableStateOf(false) }
    var isSavingDetails by remember { mutableStateOf(false) }
    var showLinkElder by remember { mutableStateOf(false) }
    var isLinkingElder by remember { mutableStateOf(false) }
    var showCheckinElderPicker by remember { mutableStateOf(false) }
    var showAddRoutine by remember { mutableStateOf(false) }
    var editingRoutine by remember { mutableStateOf<RoutineDto?>(null) }
    var isSavingRoutine by remember { mutableStateOf(false) }
    var showAddContact by remember { mutableStateOf(false) }
    var editingContact by remember { mutableStateOf<CareContactDto?>(null) }
    var isSavingContact by remember { mutableStateOf(false) }

    if (showAddReminder || editingReminder != null) {
        val targetRem = editingReminder
        AddReminderDialog(
            isSaving = isSavingReminder,
            isCaretaker = true,
            linkedElders = state.linkedElders,
            initialElderId = state.selectedElderId,
            editingReminder = targetRem,
            onDismiss = {
                showAddReminder = false
                editingReminder = null
            },
            onConfirm = { type, title, desc, scheduledIso, freq, targetElderId ->
                isSavingReminder = true
                if (targetRem != null) {
                    viewModel.updateReminderForElder(targetRem.id, type, title, desc, scheduledIso, freq) {
                        isSavingReminder = false
                        editingReminder = null
                    }
                } else {
                    viewModel.createReminderForElder(type, title, desc, scheduledIso, freq, targetElderId) {
                        isSavingReminder = false
                        showAddReminder = false
                    }
                }
            },
        )
    }

    if (showCheckinElderPicker) {
        var chosenId by remember(state.selectedElderId) { mutableStateOf(state.selectedElderId) }
        AlertDialog(
            onDismissRequest = { showCheckinElderPicker = false },
            title = { Text("Select Elder for AI Check-In Call") },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.linkedElders.forEach { elder ->
                        FilterChip(
                            selected = chosenId == elder.elderUserId,
                            onClick = { chosenId = elder.elderUserId },
                            label = { Text("${elder.elderName} (${elder.relationship})") },
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.triggerSaathiCheckinCall(chosenId)
                        showCheckinElderPicker = false
                    },
                ) {
                    Text("Schedule Call")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCheckinElderPicker = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showAddRoutine || editingRoutine != null) {
        val targetRoutine = editingRoutine
        AddRoutineDialog(
            linkedElders = state.linkedElders,
            initialElderId = state.selectedElderId,
            initialTitle = targetRoutine?.title.orEmpty(),
            isEditing = targetRoutine != null,
            isSaving = isSavingRoutine,
            onDismiss = {
                showAddRoutine = false
                editingRoutine = null
            },
            onSave = { title, category, targetElderId ->
                isSavingRoutine = true
                if (targetRoutine != null) {
                    viewModel.updateRoutineForElder(targetRoutine.id, title) {
                        isSavingRoutine = false
                        editingRoutine = null
                    }
                } else {
                    viewModel.createRoutineForElder(title, category, targetElderId) {
                        isSavingRoutine = false
                        showAddRoutine = false
                    }
                }
            },
        )
    }

    if (showAddContact || editingContact != null) {
        val targetContact = editingContact
        AddCareContactDialog(
            isSaving = isSavingContact,
            initialName = targetContact?.name.orEmpty(),
            initialRelationship = targetContact?.relationship.orEmpty(),
            initialPhone = targetContact?.phoneE164.orEmpty(),
            initialIsPrimary = targetContact?.isPrimary ?: false,
            isEditing = targetContact != null,
            onDismiss = {
                showAddContact = false
                editingContact = null
            },
            onSave = { name, rel, phone, isPrimary ->
                isSavingContact = true
                if (targetContact != null) {
                    viewModel.updateCareContactForElder(targetContact.id, name, rel, phone, isPrimary) {
                        isSavingContact = false
                        editingContact = null
                    }
                } else {
                    viewModel.addCareContactForElder(name, rel, phone, isPrimary) {
                        isSavingContact = false
                        showAddContact = false
                    }
                }
            },
        )
    }

    if (showEditDetails) {
        val currentRel = state.linkedElders
            .firstOrNull { it.elderUserId == state.selectedElderId }
            ?.relationship
            .orEmpty()
        EditElderDetailsDialog(
            initial = state.elderDetails,
            initialRelationship = currentRel,
            isSaving = isSavingDetails,
            onDismiss = { showEditDetails = false },
            onSave = { patch, newRel ->
                isSavingDetails = true
                viewModel.updateElderDetails(patch, relationship = newRel) {
                    isSavingDetails = false
                    showEditDetails = false
                }
            },
        )
    }

    if (showLinkElder) {
        LinkElderDialog(
            isSaving = isLinkingElder,
            onDismiss = { showLinkElder = false },
            onLink = { contact, rel ->
                isLinkingElder = true
                viewModel.linkElderByContact(contact, rel) {
                    isLinkingElder = false
                    showLinkElder = false
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Family Care Dashboard", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Caring for your loved ones",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onSignOut) {
                        Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = "Sign Out")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(SaathiMetrics.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(SaathiMetrics.SectionSpacing),
        ) {
            state.statusMessage?.let { msg ->
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Text(
                            msg,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            // Linked Elders Selector
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Linked Elders (${state.linkedElders.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            OutlinedButton(
                                onClick = { showLinkElder = true },
                                shape = RoundedCornerShape(50.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Link Elder")
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (state.linkedElders.isEmpty()) {
                            Text(
                                state.note ?: "No linked elders found yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = { showLinkElder = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(SaathiMetrics.MinTouchTarget),
                                shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Link Elder by Phone or Email")
                            }
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                state.linkedElders.forEach { elder ->
                                    FilterChip(
                                        selected = elder.elderUserId == state.selectedElderId,
                                        onClick = { viewModel.selectElder(elder.elderUserId) },
                                        label = {
                                            Text("${elder.elderName} (${elder.relationship})")
                                        },
                                        shape = RoundedCornerShape(50.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Pending Invitations
            if (state.pendingInvitations.isNotEmpty()) {
                item {
                    Text("Pending Invitations", style = MaterialTheme.typography.titleLarge)
                }
                items(state.pendingInvitations, key = { it.id }) { inv ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "Caregiver Invite (${inv.relationship})",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { viewModel.respondToInvitation(inv.id, accept = true) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Accept")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.respondToInvitation(inv.id, accept = false) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Decline")
                                }
                            }
                        }
                    }
                }
            }

            if (state.missedReminderAlerts.isNotEmpty()) {
                item {
                    Text(
                        "Missed Reminder Alerts",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                items(state.missedReminderAlerts.take(5), key = { it.id }) { alert ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                alert.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                alert.body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            if (state.selectedElderId != null) {
                val activeEmergencies = state.emergencyEvents.filter { it.status != "resolved" }
                if (activeEmergencies.isNotEmpty()) {
                    item {
                        Text(
                            "Active Emergency Alerts (${activeEmergencies.size})",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    items(activeEmergencies, key = { it.id }) { ev ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                            ),
                        ) {
                            Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                                Text(
                                    "Emergency (${ev.triggerType.replace('_', ' ')})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    "Status: ${ev.status} • ${formatReminderSchedule(ev.createdAt)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (ev.status != "acknowledged") {
                                        OutlinedButton(
                                            onClick = { viewModel.acknowledgeEmergency(ev.id) },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Acknowledge")
                                        }
                                    }
                                    Button(
                                        onClick = { viewModel.resolveEmergency(ev.id) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Resolve")
                                    }
                                }
                            }
                        }
                    }
                }

                // Quick Caretaker Actions
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = onOpenConversations,
                            modifier = Modifier
                                .weight(1f)
                                .height(SaathiMetrics.MinTouchTarget),
                            shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondary,
                            ),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Chats", style = MaterialTheme.typography.labelLarge)
                        }
                        Button(
                            onClick = {
                                if (state.linkedElders.size > 1) {
                                    showCheckinElderPicker = true
                                } else {
                                    viewModel.triggerSaathiCheckinCall()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(SaathiMetrics.MinTouchTarget),
                            shape = RoundedCornerShape(SaathiMetrics.ButtonRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp),
                        ) {
                            Icon(Icons.Rounded.Call, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("AI Check-In", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // Elder Profile & Health Details Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(SaathiMetrics.CardPadding),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Rounded.Favorite,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Elder Profile & Health", style = MaterialTheme.typography.titleMedium)
                                }
                                OutlinedButton(
                                    onClick = { showEditDetails = true },
                                    shape = RoundedCornerShape(50.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit")
                                }
                            }
                            val d = state.elderDetails
                            if (d != null) {
                                Text(
                                    "${d.displayName}${d.age?.let { " • Age $it" } ?: ""}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (!d.city.isNullOrBlank()) {
                                    Text(
                                        "📍 ${d.city} • Language: ${d.preferredLanguage}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        "Language: ${d.preferredLanguage}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (d.medicalConditions.isNotEmpty()) {
                                    Text("🩺 Conditions: ${d.medicalConditions.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
                                }
                                if (d.allergies.isNotEmpty()) {
                                    Text("⚠️ Allergies: ${d.allergies.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
                                }
                                if (!d.preferredHospitalName.isNullOrBlank()) {
                                    Text("🏥 Hospital: ${d.preferredHospitalName}", style = MaterialTheme.typography.bodyMedium)
                                }
                                if (!d.healthNotes.isNullOrBlank()) {
                                    Text("📝 Notes: ${d.healthNotes}", style = MaterialTheme.typography.bodyMedium)
                                }
                            } else {
                                Text(
                                    "Tap Edit to update elder details & medical info.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // 7-Day Wellness Summary
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text("💚  7-Day Wellness Summary", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(12.dp))
                            if (state.summary != null) {
                                val s = state.summary!!
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    WellnessStatTile(
                                        label = "Check-ins",
                                        value = "${s.checkinCount}",
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WellnessStatTile(
                                        label = "Trend",
                                        value = s.trendDirection.replaceFirstChar { it.uppercase() },
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    WellnessStatTile(
                                        label = "Avg Mood",
                                        value = "${s.avgMood ?: "-"}",
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WellnessStatTile(
                                        label = "Avg Energy",
                                        value = "${s.avgEnergy ?: "-"}",
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            } else {
                                Text(
                                    state.note ?: "Loading...",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // Elder Reminders
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Notifications,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Elder Reminders", style = MaterialTheme.typography.titleLarge)
                        }
                        OutlinedButton(
                            onClick = { showAddReminder = true },
                            shape = RoundedCornerShape(50.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Set Reminder")
                        }
                    }
                }

                if (state.reminders.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                                Text(
                                    "No reminders set for elder yet.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = { showAddReminder = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Set Daily Medicine Reminder")
                                }
                            }
                        }
                    }
                } else {
                    items(state.reminders, key = { it.id }) { rem ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        ) {
                            Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        rem.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { editingReminder = rem }) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Edit reminder")
                                    }
                                    IconButton(onClick = { viewModel.deleteReminderForElder(rem.id) }) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Delete reminder",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                val baseFreq = rem.frequency.substringBefore(":")
                                val styleLabel = if (rem.frequency.endsWith(":call")) "Voice Call" else "Alert"
                                Text(
                                    "${rem.reminderType.replaceFirstChar { it.uppercase() }} • ${formatReminderSchedule(rem.scheduledAt)} • $baseFreq ($styleLabel)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!rem.description.isNullOrBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(rem.description, style = MaterialTheme.typography.bodyMedium)
                                }
                                if (rem.status != "completed") {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = { viewModel.markReminderDone(rem.id) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Mark Done")
                                    }
                                } else {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "✓ Completed",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }

                // Daily Routines
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Daily Routines", style = MaterialTheme.typography.titleLarge)
                        }
                        OutlinedButton(
                            onClick = { showAddRoutine = true },
                            shape = RoundedCornerShape(50.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Add Routine")
                        }
                    }
                }

                if (state.routines.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Text(
                                "No daily routines set yet.",
                                modifier = Modifier.padding(SaathiMetrics.CardPadding),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(state.routines, key = { it.id }) { routine ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(SaathiMetrics.CardPadding),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(routine.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        routine.category.replace('_', ' ').replaceFirstChar { it.uppercase() } +
                                            if (routine.completedToday) " • ✓ Done today" else "",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (routine.completedToday) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                IconButton(onClick = { editingRoutine = routine }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit routine")
                                }
                                IconButton(onClick = { viewModel.deleteRoutineForElder(routine.id) }) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Delete routine",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                // Emergency Contacts
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Emergency Contacts (${state.careContacts.size})", style = MaterialTheme.typography.titleLarge)
                        }
                        OutlinedButton(
                            onClick = { showAddContact = true },
                            shape = RoundedCornerShape(50.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Add Contact")
                        }
                    }
                }

                if (state.careContacts.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Text(
                                "No emergency contacts yet. Tap Add Contact above.",
                                modifier = Modifier.padding(SaathiMetrics.CardPadding),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(state.careContacts, key = { it.id }) { contact ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(SaathiMetrics.CardPadding),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${contact.name} (${contact.relationship})" +
                                            if (contact.isPrimary) " ★ Primary" else "",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        "${contact.phoneE164} • Priority ${contact.priority}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { editingContact = contact }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit contact")
                                }
                                if (state.careContacts.size > 1) {
                                    IconButton(onClick = { viewModel.deleteCareContactForElder(contact.id) }) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Delete contact",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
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
                    }
                }

                // Family Calls & Visits
                item {
                    Text("Family Calls & Visits", style = MaterialTheme.typography.titleLarge)
                }

                if (state.engagements.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Text(
                                "No scheduled calls or visits yet.",
                                modifier = Modifier.padding(SaathiMetrics.CardPadding),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(state.engagements, key = { it.id }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        ) {
                            Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${item.engagementType} • ${item.status}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditElderDetailsDialog(
    initial: ElderDetailsDto?,
    initialRelationship: String,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (ElderDetailsPatchRequest, String) -> Unit,
) {
    var relationship by remember { mutableStateOf(initialRelationship) }
    var displayName by remember { mutableStateOf(initial?.displayName.orEmpty()) }
    var ageText by remember { mutableStateOf(initial?.age?.toString().orEmpty()) }
    var city by remember { mutableStateOf(initial?.city.orEmpty()) }
    var language by remember { mutableStateOf(initial?.preferredLanguage ?: "hi-IN") }
    var conditionsText by remember { mutableStateOf(initial?.medicalConditions?.joinToString(", ").orEmpty()) }
    var allergiesText by remember { mutableStateOf(initial?.allergies?.joinToString(", ").orEmpty()) }
    var hospital by remember { mutableStateOf(initial?.preferredHospitalName.orEmpty()) }
    var notes by remember { mutableStateOf(initial?.healthNotes.orEmpty()) }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text("Elder Details & Health Info", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = relationship,
                    onValueChange = { relationship = it },
                    label = { Text("Relationship (e.g. Mom, Dad, Grandfather)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Full Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ageText,
                    onValueChange = { ageText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Age") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = city,
                    onValueChange = { city = it },
                    label = { Text("City") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Preferred Language", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Hindi" to "hi-IN",
                        "English" to "en-IN",
                        "Bhojpuri" to "bho-IN",
                        "Marathi" to "mr-IN",
                        "Tamil" to "ta-IN",
                    ).forEach { (label, code) ->
                        FilterChip(
                            selected = language == code,
                            onClick = { language = code },
                            label = { Text(label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = conditionsText,
                    onValueChange = { conditionsText = it },
                    label = { Text("Medical Conditions (comma-separated)") },
                    placeholder = { Text("e.g. Diabetes, Hypertension") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = allergiesText,
                    onValueChange = { allergiesText = it },
                    label = { Text("Allergies (comma-separated)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = hospital,
                    onValueChange = { hospital = it },
                    label = { Text("Preferred Hospital") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Health & Care Notes") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val splitCsv = { raw: String ->
                        raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    }
                    onSave(
                        ElderDetailsPatchRequest(
                            displayName = displayName.trim().ifBlank { null },
                            preferredLanguage = language,
                            age = ageText.toIntOrNull(),
                            city = city.trim(),
                            medicalConditions = splitCsv(conditionsText),
                            allergies = splitCsv(allergiesText),
                            preferredHospitalName = hospital.trim(),
                            healthNotes = notes.trim(),
                        ),
                        relationship.trim(),
                    )
                },
                enabled = !isSaving,
            ) {
                Text(if (isSaving) "Saving..." else "Save Details")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun WellnessStatTile(
    label: String,
    value: String,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun LinkElderDialog(
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onLink: (elderContact: String, relationship: String) -> Unit,
) {
    var contact by remember { mutableStateOf("") }
    var relationship by remember { mutableStateOf("Son") }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text("Link Elder Account", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Enter the phone number or email the elder used to sign into Saathi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = contact,
                    onValueChange = {
                        contact = it
                        errorText = null
                    },
                    label = { Text("Elder Phone or Email *") },
                    placeholder = { Text("e.g. anshumanp701@gmail.com or 6393125739") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = relationship,
                    onValueChange = { relationship = it },
                    label = { Text("Your Relationship") },
                    placeholder = { Text("e.g. Son, Daughter, Caretaker") },
                    modifier = Modifier.fillMaxWidth(),
                )
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (contact.trim().length < 3) {
                        errorText = "Enter a valid phone number or email."
                        return@Button
                    }
                    onLink(contact, relationship)
                },
                enabled = !isSaving,
            ) {
                Text(if (isSaving) "Linking..." else "Link Elder")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRoutineDialog(
    linkedElders: List<LinkedElderDto>,
    initialElderId: String?,
    initialTitle: String = "",
    isEditing: Boolean = false,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (title: String, category: String, targetElderId: String?) -> Unit,
) {
    var targetElderId by remember(initialElderId, linkedElders) {
        mutableStateOf(initialElderId ?: linkedElders.firstOrNull()?.elderUserId)
    }
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    var category by remember { mutableStateOf("walking") }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = {
            Text(
                if (isEditing) "Edit Daily Routine" else "Add Daily Routine",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (linkedElders.isNotEmpty() && !isEditing) {
                    Text("For Elder", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        linkedElders.forEach { elder ->
                            FilterChip(
                                selected = targetElderId == elder.elderUserId,
                                onClick = { targetElderId = elder.elderUserId },
                                label = { Text("${elder.elderName} (${elder.relationship})") },
                            )
                        }
                    }
                }
                Text("Category", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "walking" to "Walking",
                        "hydration" to "Water",
                        "medication_habit" to "Medicine",
                        "hobby" to "Hobby",
                        "other" to "Other",
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = category == key,
                            onClick = { category = key },
                            label = { Text(label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        errorText = null
                    },
                    label = { Text("Routine Title *") },
                    placeholder = { Text("e.g. Morning 20 min walk") },
                    modifier = Modifier.fillMaxWidth(),
                )
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.trim().isBlank()) {
                        errorText = "Enter a routine title."
                        return@Button
                    }
                    onSave(title, category, targetElderId)
                },
                enabled = !isSaving,
            ) {
                Text(if (isSaving) "Saving..." else "Save Routine")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        },
    )
}
