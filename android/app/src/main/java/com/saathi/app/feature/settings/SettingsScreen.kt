package com.saathi.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.saathi.app.feature.companion.CheckinCallScheduler
import com.saathi.app.feature.reminders.ReminderAlarmScheduler
import kotlin.math.roundToInt
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.ConsentItemDto
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.UpdateConsentRequest
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

data class SettingsUiState(
    val consents: List<ConsentItemDto> = emptyList(),
    val fontScale: Float = 1.0f,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
) : ViewModel() {
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val session = sessionStore.sessionFlow.first()
            val elderId = session.activeElderId ?: return@launch
            val items = runCatching { apiService.listConsents(elderId).items }.getOrDefault(emptyList())
            _uiState.value = SettingsUiState(consents = items, fontScale = session.fontScale)
        }
    }

    fun toggleConsent(consentType: String, granted: Boolean) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            runCatching {
                apiService.updateConsent(elderId, consentType, UpdateConsentRequest(granted))
            }.onSuccess { updated ->
                _uiState.value = _uiState.value.copy(
                    consents = _uiState.value.consents.map {
                        if (it.consentType == consentType) updated else it
                    }
                )
            }
        }
    }

    fun setFontScale(scale: Float) {
        viewModelScope.launch {
            sessionStore.updateFontScale(scale)
            _uiState.value = _uiState.value.copy(fontScale = scale)
        }
    }

    fun signOut() {
        viewModelScope.launch { sessionStore.clear() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onEditSetup: (() -> Unit)? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var checkinEnabled by remember { mutableStateOf(CheckinCallScheduler.isCheckinEnabled(context)) }
    var checkinHours by remember { mutableStateOf(CheckinCallScheduler.getIntervalHours(context)) }
    var quietHoursEnabled by remember { mutableStateOf(CheckinCallScheduler.isQuietHoursEnabled(context)) }
    var quietStartHour by remember { mutableStateOf(CheckinCallScheduler.getQuietStartHour(context)) }
    var quietEndHour by remember { mutableStateOf(CheckinCallScheduler.getQuietEndHour(context)) }
    var followupRetryCount by remember { mutableStateOf(ReminderAlarmScheduler.getMaxRetries(context)) }
    var followupRetryMinutes by remember { mutableStateOf(ReminderAlarmScheduler.getRetryIntervalMinutes(context)) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & Privacy", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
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
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                ) {
                    Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                        Text(
                            "Text Size (${String.format(Locale.US, "%.1fx", state.fontScale)})",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(6.dp))
                        Slider(
                            value = state.fontScale,
                            onValueChange = { viewModel.setFontScale(it) },
                            valueRange = 1.0f..1.6f,
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Automatic Check-In Calls", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    if (checkinEnabled) {
                                        "Saathi calls every $checkinHours ${if (checkinHours == 1) "hour" else "hours"}"
                                    } else {
                                        "Automatic check-in calls are off"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = checkinEnabled,
                                onCheckedChange = {
                                    checkinEnabled = it
                                    CheckinCallScheduler.setCheckinEnabled(context, it)
                                },
                            )
                        }
                        if (checkinEnabled) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Check-In Frequency: Every $checkinHours ${if (checkinHours == 1) "hour" else "hours"}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Slider(
                                value = checkinHours.toFloat(),
                                onValueChange = {
                                    val hrs = it.roundToInt().coerceIn(1, 12)
                                    checkinHours = hrs
                                    CheckinCallScheduler.setIntervalHours(context, hrs)
                                },
                                valueRange = 1f..12f,
                                steps = 10,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Quiet Hours (${formatHourLabel(quietStartHour)} – ${formatHourLabel(quietEndHour)})",
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        "Pause automatic check-in calls at night",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = quietHoursEnabled,
                                    onCheckedChange = {
                                        quietHoursEnabled = it
                                        CheckinCallScheduler.setQuietHoursEnabled(context, it)
                                    },
                                )
                            }
                            if (quietHoursEnabled) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Quiet Hours Start: ${formatHourLabel(quietStartHour)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Slider(
                                    value = quietStartHour.toFloat(),
                                    onValueChange = {
                                        val hr = it.roundToInt().coerceIn(18, 23)
                                        quietStartHour = hr
                                        CheckinCallScheduler.setQuietStartHour(context, hr)
                                    },
                                    valueRange = 18f..23f,
                                    steps = 4,
                                )
                                Text(
                                    "Quiet Hours End: ${formatHourLabel(quietEndHour)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Slider(
                                    value = quietEndHour.toFloat(),
                                    onValueChange = {
                                        val hr = it.roundToInt().coerceIn(5, 11)
                                        quietEndHour = hr
                                        CheckinCallScheduler.setQuietEndHour(context, hr)
                                    },
                                    valueRange = 5f..11f,
                                    steps = 5,
                                )
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Text(
                            if (followupRetryCount == 0) {
                                "Follow-up Retries: Off"
                            } else {
                                "Follow-up Retries: $followupRetryCount times"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "How many times to retry a missed reminder or call",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = followupRetryCount.toFloat(),
                            onValueChange = {
                                val count = it.roundToInt().coerceIn(0, 10)
                                followupRetryCount = count
                                ReminderAlarmScheduler.setMaxRetries(context, count)
                            },
                            valueRange = 0f..10f,
                            steps = 9,
                        )
                        if (followupRetryCount > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Retry Every: $followupRetryMinutes min",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "Wait time between each follow-up retry",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Slider(
                                value = followupRetryMinutes.toFloat(),
                                onValueChange = {
                                    val mins = it.roundToInt().coerceIn(1, 30)
                                    followupRetryMinutes = mins
                                    ReminderAlarmScheduler.setRetryIntervalMinutes(context, mins)
                                },
                                valueRange = 1f..30f,
                                steps = 28,
                            )
                        }
                    }
                }
            }

            if (state.consents.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    ) {
                        Column(modifier = Modifier.padding(SaathiMetrics.CardPadding)) {
                            Text("Privacy & Consents", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            state.consents.forEachIndexed { idx, item ->
                                if (idx > 0) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        item.consentType.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = item.granted,
                                        onCheckedChange = { viewModel.toggleConsent(item.consentType, it) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(SaathiMetrics.CardPadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Account", style = MaterialTheme.typography.titleMedium)
                        if (onEditSetup != null) {
                            OutlinedButton(
                                onClick = onEditSetup,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(SaathiMetrics.MinTouchTarget),
                            ) {
                                Text("Edit Profile, Health & Emergency Contact")
                            }
                        }
                        OutlinedButton(
                            onClick = { CheckinCallScheduler.showIncomingCheckinCall(context) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SaathiMetrics.MinTouchTarget),
                        ) {
                            Text("Test 3-Hr Check-In Call Now")
                        }
                        OutlinedButton(
                            onClick = { viewModel.signOut() },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SaathiMetrics.MinTouchTarget),
                        ) {
                            Text("Sign Out")
                        }
                    }
                }
            }
        }
    }
}

private fun formatHourLabel(hour24: Int): String {
    val h = ((hour24 % 24) + 24) % 24
    return when {
        h == 0 -> "12 AM"
        h < 12 -> "$h AM"
        h == 12 -> "12 PM"
        else -> "${h - 12} PM"
    }
}
