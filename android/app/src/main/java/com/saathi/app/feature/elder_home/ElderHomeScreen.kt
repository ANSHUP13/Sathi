package com.saathi.app.feature.elder_home

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.database.CachedCareContactEntity
import com.saathi.app.core.database.CachedReminderEntity
import com.saathi.app.core.database.CareContactDao
import com.saathi.app.core.database.LocalWellnessCheckinEntity
import com.saathi.app.core.database.ReminderDao
import com.saathi.app.core.database.SyncMutationDao
import com.saathi.app.core.database.SyncMutationEntity
import com.saathi.app.core.database.WellnessCheckinDao
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.CareContactCreateRequest
import com.saathi.app.core.network.CareContactPatchRequest
import com.saathi.app.core.network.HealthReminderCreateRequest
import com.saathi.app.core.network.HealthReminderDto
import com.saathi.app.core.network.HealthReminderPatchRequest
import com.saathi.app.core.network.RoutineCompleteRequest
import com.saathi.app.core.network.RoutineDto
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.UpdateConsentRequest
import com.saathi.app.core.network.WellnessCheckinInput
import com.saathi.app.core.sync.SyncWorker
import com.saathi.app.feature.companion.CheckinCallScheduler
import com.saathi.app.feature.contacts.AddCareContactDialog
import com.saathi.app.feature.emergency.placeDirectPhoneCall
import com.saathi.app.feature.reminders.AddReminderDialog
import com.saathi.app.feature.reminders.ReminderAlarmScheduler
import com.saathi.app.feature.reminders.formatReminderSchedule
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject

data class ElderHomeUiState(
    val displayName: String = "",
    val reminders: List<CachedReminderEntity> = emptyList(),
    val remoteReminders: List<HealthReminderDto> = emptyList(),
    val careContacts: List<CachedCareContactEntity> = emptyList(),
    val routines: List<RoutineDto> = emptyList(),
    val completedRoutineIds: Set<String> = emptySet(),
    val pendingSyncCount: Int = 0,
    val statusBanner: String? = null,
    val showVoiceConsentPrompt: Boolean = false,
    val isCallActionInFlight: Boolean = false,
)

@HiltViewModel
class ElderHomeViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
    private val reminderDao: ReminderDao,
    private val careContactDao: CareContactDao,
    private val wellnessCheckinDao: WellnessCheckinDao,
    private val syncMutationDao: SyncMutationDao,
    private val json: Json,
) : ViewModel() {

    private val banner = MutableStateFlow<String?>(null)
    private val showVoiceConsentDialog = MutableStateFlow(false)
    private val callInFlight = MutableStateFlow(false)
    private val routinesFlow = MutableStateFlow<List<RoutineDto>>(emptyList())
    private val completedRoutinesFlow = MutableStateFlow<Set<String>>(emptySet())
    private val remoteRemindersFlow = MutableStateFlow<List<HealthReminderDto>>(emptyList())

    @Suppress("OPT_IN_USAGE")
    val uiState: StateFlow<ElderHomeUiState> = sessionStore.sessionFlow
        .flatMapLatest { session ->
            val elderId = session.activeElderId ?: ""
            combine(
                reminderDao.observeForElder(elderId),
                careContactDao.observeForElder(elderId),
                syncMutationDao.observePendingCount(),
                banner,
                showVoiceConsentDialog,
                callInFlight,
                routinesFlow,
                completedRoutinesFlow,
                remoteRemindersFlow,
            ) { vals ->
                @Suppress("UNCHECKED_CAST")
                ElderHomeUiState(
                    displayName = session.displayName,
                    reminders = vals[0] as List<CachedReminderEntity>,
                    careContacts = vals[1] as List<CachedCareContactEntity>,
                    pendingSyncCount = vals[2] as Int,
                    statusBanner = vals[3] as String?,
                    showVoiceConsentPrompt = vals[4] as Boolean,
                    isCallActionInFlight = vals[5] as Boolean,
                    routines = vals[6] as List<RoutineDto>,
                    completedRoutineIds = vals[7] as Set<String>,
                    remoteReminders = vals[8] as List<HealthReminderDto>,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ElderHomeUiState())

    init {
        refreshFromServer()
    }

    fun refreshFromServer() {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            try {
                coroutineScope {
                    val remindersDef = async { apiService.listHealthReminders(elderId).items }
                    val contactsDef = async { apiService.listCareContacts(elderId).items }
                    val routinesDef = async {
                        runCatching { apiService.listRoutines(elderId).items }.getOrDefault(emptyList())
                    }

                    val fetchedReminders = remindersDef.await()
                    remoteRemindersFlow.value = fetchedReminders
                    val reminders = fetchedReminders.map {
                        CachedReminderEntity(it.id, elderId, it.title, it.reminderType, it.scheduledAt, it.status)
                    }
                    reminderDao.upsertAll(reminders)

                    val contacts = contactsDef.await().map {
                        CachedCareContactEntity(
                            it.id, elderId, it.name, it.relationship, it.phoneE164, it.priority, it.isPrimary
                        )
                    }
                    careContactDao.replaceForElder(elderId, contacts)

                    val fetchedRoutines = routinesDef.await()
                    routinesFlow.value = fetchedRoutines
                    completedRoutinesFlow.value = fetchedRoutines
                        .filter { it.completedToday }
                        .map { it.id }
                        .toSet()
                }
            } catch (_: Exception) {
                // Offline mode: cached Room rows remain visible
            }
        }
    }

    fun completeRoutine(routineId: String) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            val today = LocalDate.now().toString()
            runCatching {
                apiService.completeRoutine(
                    elderId = elderId,
                    routineId = routineId,
                    idempotencyKey = "routine_${routineId}_$today",
                    request = RoutineCompleteRequest(completionDate = today),
                )
            }.onSuccess {
                completedRoutinesFlow.value = completedRoutinesFlow.value + routineId
                banner.value = "✓ Routine completed for today!"
            }.onFailure { e ->
                banner.value = "Could not complete routine: ${e.message ?: "Network error"}"
            }
        }
    }

    fun callSaathiNow() {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            executeCall(elderId = elderId, grantConsentFirst = false)
        }
    }

    fun grantVoiceConsentAndCall() {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            executeCall(elderId = elderId, grantConsentFirst = true)
        }
    }

    private suspend fun executeCall(elderId: String, grantConsentFirst: Boolean) {
        callInFlight.value = true
        try {
            if (grantConsentFirst) {
                apiService.updateConsent(
                    elderId = elderId,
                    consentType = "ai_voice_calls",
                    request = UpdateConsentRequest(granted = true),
                )
                showVoiceConsentDialog.value = false
            }
            val call = apiService.triggerCall(elderId, "call_${UUID.randomUUID()}")
            val prefix = if (grantConsentFirst) "AI Voice Calls enabled. " else ""
            banner.value = "${prefix}Saathi call requested (status: ${call.status})."
        } catch (e: HttpException) {
            val rawBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
            val errCode = extractApiField(rawBody, "code")
            val errMsg = extractApiField(rawBody, "message")
            if (!grantConsentFirst && e.code() == 403 && (errCode == "CONSENT_REQUIRED" || rawBody.isNullOrBlank())) {
                showVoiceConsentDialog.value = true
                banner.value = null
            } else {
                showVoiceConsentDialog.value = false
                banner.value = "Could not start call: ${errMsg ?: e.message()}"
            }
        } catch (e: Exception) {
            showVoiceConsentDialog.value = false
            banner.value = "Could not start call: ${e.message ?: "Network error"}"
        } finally {
            callInFlight.value = false
        }
    }

    fun dismissVoiceConsentPrompt() {
        showVoiceConsentDialog.value = false
        banner.value = "Enable AI Voice Calls in Privacy & Settings whenever you're ready to talk to Saathi."
    }

    private fun extractApiField(rawBody: String?, field: String): String? {
        if (rawBody.isNullOrBlank()) return null
        return runCatching {
            json.parseToJsonElement(rawBody)
                .jsonObject["error"]?.jsonObject?.get(field)?.jsonPrimitive?.content
        }.getOrNull()
    }

    fun recordQuickMood(context: Context, moodScore: Int) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            val today = LocalDate.now().toString()
            val mutationId = UUID.randomUUID().toString()
            wellnessCheckinDao.upsert(
                LocalWellnessCheckinEntity(
                    checkinDate = today,
                    elderId = elderId,
                    mood = moodScore,
                    energy = null,
                    note = null,
                    syncStatus = "PENDING",
                    clientMutationId = mutationId,
                )
            )
            val payload = WellnessCheckinInput(
                checkinDate = today,
                mood = moodScore,
                clientMutationId = mutationId,
            )
            syncMutationDao.enqueue(
                SyncMutationEntity(
                    clientMutationId = mutationId,
                    elderId = elderId,
                    mutationType = "WELLNESS_CHECKIN",
                    targetId = null,
                    payloadJson = json.encodeToString(payload),
                    createdAtEpochMs = System.currentTimeMillis(),
                )
            )
            SyncWorker.enqueue(context)
            banner.value = "Check-in saved. Syncing automatically."
        }
    }

    fun markReminderDone(reminderId: String) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching {
                apiService.completeHealthReminder(
                    elderId = elderId,
                    reminderId = reminderId,
                    idempotencyKey = "done_${reminderId}",
                )
                // Locally remove from list so UI updates immediately
                reminderDao.deleteById(reminderId)
                banner.value = "✓ Reminder marked as done"
            }.onFailure { e ->
                banner.value = "Could not mark done: ${e.message ?: "Network error"}"
            }
        }
    }

    fun createReminder(
        reminderType: String,
        title: String,
        description: String?,
        scheduledAtIso: String,
        frequency: String,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching {
                val created = apiService.createHealthReminder(
                    elderId = elderId,
                    request = HealthReminderCreateRequest(
                        reminderType = reminderType,
                        title = title,
                        description = description,
                        scheduledAt = scheduledAtIso,
                        frequency = frequency,
                        source = "user",
                    ),
                )
                reminderDao.upsertAll(
                    listOf(
                        CachedReminderEntity(
                            id = created.id,
                            elderId = elderId,
                            title = created.title,
                            reminderType = created.reminderType,
                            scheduledAt = created.scheduledAt,
                            status = created.status,
                        )
                    )
                )
                remoteRemindersFlow.value = remoteRemindersFlow.value + created
                banner.value = "Reminder added: ${created.title}"
            }.onFailure { e ->
                banner.value = "Could not add reminder: ${e.message ?: "Network error"}"
            }
            onComplete()
        }
    }

    fun addCareContact(
        name: String,
        relationship: String,
        phoneE164: String,
        isPrimary: Boolean,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            val existing = uiState.value.careContacts
            val nextPriority = ((existing.maxOfOrNull { it.priority } ?: 0) + 1).coerceIn(1, 20)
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
                careContactDao.upsertAll(
                    listOf(
                        CachedCareContactEntity(
                            created.id,
                            elderId,
                            created.name,
                            created.relationship,
                            created.phoneE164,
                            created.priority,
                            created.isPrimary,
                        )
                    )
                )
                refreshFromServer()
                banner.value = "Emergency contact added: ${created.name}"
            }.onFailure { e ->
                banner.value = "Could not add contact: ${e.message ?: "Network error"}"
            }
            onComplete()
        }
    }

    fun updateReminder(
        reminderId: String,
        reminderType: String,
        title: String,
        description: String?,
        scheduledAtIso: String,
        frequency: String,
        onComplete: () -> Unit,
    ) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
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
                reminderDao.upsertAll(
                    listOf(
                        CachedReminderEntity(
                            updated.id, elderId, updated.title, updated.reminderType, updated.scheduledAt, updated.status
                        )
                    )
                )
                refreshFromServer()
                banner.value = "Reminder updated: ${updated.title}"
            }.onFailure { e ->
                banner.value = "Could not update reminder: ${e.message ?: "Network error"}"
            }
            onComplete()
        }
    }

    fun deleteReminder(reminderId: String) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching { apiService.deleteHealthReminder(elderId, reminderId) }
                .onSuccess {
                    reminderDao.deleteById(reminderId)
                    remoteRemindersFlow.value = remoteRemindersFlow.value.filterNot { it.id == reminderId }
                    banner.value = "Reminder deleted."
                }
                .onFailure { e ->
                    banner.value = "Could not delete reminder: ${e.message ?: "Network error"}"
                }
        }
    }

    fun updateCareContact(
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
            }.onSuccess { updated ->
                refreshFromServer()
                banner.value = "Contact updated: ${updated.name}"
            }.onFailure { e ->
                banner.value = "Could not update contact: ${e.message ?: "Network error"}"
            }
            onComplete()
        }
    }

    fun deleteCareContact(contactId: String) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching { apiService.deleteCareContact(elderId, contactId) }
                .onSuccess {
                    careContactDao.deleteById(contactId)
                    banner.value = "Emergency contact removed."
                }
                .onFailure { e ->
                    banner.value = "Could not remove contact: ${e.message ?: "Network error"}"
                }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ElderHomeScreen(
    onOpenCompanion: () -> Unit,
    onOpenEmergency: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenConversations: () -> Unit,
    viewModel: ElderHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshFromServer()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var showAddReminder by remember { mutableStateOf(false) }
    var editingReminder by remember { mutableStateOf<HealthReminderDto?>(null) }
    var isSavingReminder by remember { mutableStateOf(false) }
    var pendingCallNumber by remember { mutableStateOf<String?>(null) }
    val needsFullScreenPerm = remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == false,
        )
    }
    val needsOverlayPerm = remember {
        mutableStateOf(!Settings.canDrawOverlays(context))
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val number = pendingCallNumber ?: return@rememberLauncherForActivityResult
        pendingCallNumber = null
        val action = if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL
        context.startActivity(Intent(action, Uri.parse("tel:$number")))
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        CheckinCallScheduler.scheduleNext(context)
        while (true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                needsFullScreenPerm.value =
                    context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == false
            }
            needsOverlayPerm.value = !Settings.canDrawOverlays(context)
            kotlinx.coroutines.delay(120_000L)
            viewModel.refreshFromServer()
        }
    }

    LaunchedEffect(state.remoteReminders) {
        if (state.remoteReminders.isNotEmpty()) {
            ReminderAlarmScheduler.scheduleFromDtos(context, state.remoteReminders)
        }
    }

    if (showAddReminder || editingReminder != null) {
        val targetRem = editingReminder
        AddReminderDialog(
            isSaving = isSavingReminder,
            isCaretaker = false,
            editingReminder = targetRem,
            onDismiss = {
                showAddReminder = false
                editingReminder = null
            },
            onConfirm = { type, title, desc, scheduledIso, freq, _ ->
                isSavingReminder = true
                if (targetRem != null) {
                    viewModel.updateReminder(targetRem.id, type, title, desc, scheduledIso, freq) {
                        isSavingReminder = false
                        editingReminder = null
                    }
                } else {
                    viewModel.createReminder(type, title, desc, scheduledIso, freq) {
                        isSavingReminder = false
                        showAddReminder = false
                    }
                }
            },
        )
    }

    if (state.showVoiceConsentPrompt) {
        AlertDialog(
            onDismissRequest = { if (!state.isCallActionInFlight) viewModel.dismissVoiceConsentPrompt() },
            title = { Text("Allow AI Voice Calls?") },
            text = {
                Text(
                    "Saathi needs your permission to place AI companion voice calls to your phone. Allow AI Voice Calls now?",
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.grantVoiceConsentAndCall() },
                    enabled = !state.isCallActionInFlight,
                ) {
                    Text(if (state.isCallActionInFlight) "Enabling..." else "Allow & Call Saathi")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissVoiceConsentPrompt() },
                    enabled = !state.isCallActionInFlight,
                ) {
                    Text("Not Now")
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "नमस्ते, ${state.displayName.ifBlank { "Friend" }} 🙏",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            "Your Saathi is here for you",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshFromServer() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
            ) {
                NavigationBarItem(
                    selected = true,
                    onClick = { },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = "Home") },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenConversations,
                    icon = { Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = "Chats") },
                    label = { Text("Chats") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenProfile,
                    icon = { Icon(Icons.Rounded.Person, contentDescription = "Profile") },
                    label = { Text("Profile") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenSettings,
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(SaathiMetrics.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(SaathiMetrics.SectionSpacing),
        ) {
            if (needsOverlayPerm.value) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "Allow Calls Over Other Apps",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Allow 'Display over other apps' so Saathi calls pop up directly even while you are using other apps.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Enable Direct Call Screen")
                            }
                        }
                    }
                }
            }
            if (needsFullScreenPerm.value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "Allow Full-Screen Reminder Calls",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Android requires permission so Saathi's 3-hour check-in and reminder calls can ring full-screen.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Enable Full-Screen Calls")
                            }
                        }
                    }
                }
            }

            if (state.pendingSyncCount > 0 || state.statusBanner != null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.pendingSyncCount > 0) {
                            Text(
                                "${state.pendingSyncCount} update(s) waiting to sync",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                        state.statusBanner?.let {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                            ) {
                                Text(
                                    it,
                                    modifier = Modifier.padding(14.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onOpenCompanion,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.EmergencyButtonHeight),
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                "Talk to Saathi",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                            )
                            Text(
                                "I'm here to listen 🤗",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.8f),
                            )
                        }
                    }

                    Button(
                        onClick = onOpenEmergency,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.EmergencyButtonHeight),
                        shape = RoundedCornerShape(20.dp),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("SOS / Urgent Help", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            Text("Call emergency services", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }

            if (state.careContacts.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(SaathiMetrics.CardPadding),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Call, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Quick Call Family", style = MaterialTheme.typography.titleMedium)
                            }
                            state.careContacts.distinctBy { it.phoneE164 }.forEach { contact ->
                                OutlinedButton(
                                    onClick = {
                                        placeDirectPhoneCall(context, contact.phoneE164) { num ->
                                            pendingCallNumber = num
                                            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(SaathiMetrics.MinTouchTarget),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Icon(Icons.Rounded.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            contact.name + if (contact.isPrimary) "  ⭐" else "",
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        Text(contact.relationship, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                        Text("💭  How are you feeling today?", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf("😊 Great" to 5, "🙂 Okay" to 3, "😔 Low" to 1).forEach { (label, score) ->
                                OutlinedButton(
                                    onClick = { viewModel.recordQuickMood(context, score) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(SaathiMetrics.MinTouchTarget),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    ),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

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
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Upcoming Reminders", style = MaterialTheme.typography.titleLarge)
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
                        Text("Add")
                    }
                }
            }

            val upcomingReminders = state.reminders.filter { it.status != "completed" }
            if (upcomingReminders.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text(
                                "All caught up! No upcoming reminders right now.",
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
                                Text("Add Medicine or Checkup Reminder")
                            }
                        }
                    }
                }
            } else {
                items(upcomingReminders, key = { it.id }) { rem ->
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
                                IconButton(
                                    onClick = {
                                        val dto = state.remoteReminders.firstOrNull { it.id == rem.id }
                                            ?: HealthReminderDto(
                                                id = rem.id,
                                                title = rem.title,
                                                reminderType = rem.reminderType,
                                                scheduledAt = rem.scheduledAt,
                                                status = rem.status,
                                            )
                                        editingReminder = dto
                                    },
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit reminder")
                                }
                                IconButton(
                                    onClick = {
                                        ReminderAlarmScheduler.acknowledgeAndCancel(context, rem.id)
                                        viewModel.deleteReminder(rem.id)
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Delete reminder",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${rem.reminderType.replaceFirstChar { it.uppercase() }} • ${formatReminderSchedule(rem.scheduledAt)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (rem.status != "completed") {
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = {
                                        ReminderAlarmScheduler.acknowledgeAndCancel(context, rem.id)
                                        viewModel.markReminderDone(rem.id)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Mark as Done")
                                }
                            } else {
                                Spacer(Modifier.height(6.dp))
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

            val pendingRoutines = state.routines.filter { it.id !in state.completedRoutineIds }
            if (pendingRoutines.isNotEmpty()) {
                item {
                    Text("Daily Routines", style = MaterialTheme.typography.titleLarge)
                }
                items(pendingRoutines, key = { it.id }) { routine ->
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
                                    routine.category.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(onClick = { viewModel.completeRoutine(routine.id) }) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Done")
                            }
                        }
                    }
                }
            }
        }
    }
}
