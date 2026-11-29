package com.saathi.app.feature.emergency

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.database.CachedCareContactEntity
import com.saathi.app.core.database.CareContactDao
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

private const val ACTION_SOS_SMS_SENT = "com.saathi.app.SOS_SMS_SENT"
private const val TAG_SOS = "SaathiSOS"

data class EmergencyUiState(
    val triggeredEventId: String? = null,
    val statusText: String = "Sending SOS in 3 seconds...",
    val smsStatusText: String? = null,
    val smsFailed: Boolean = false,
    val offlineFallbackRequired: Boolean = false,
    val primaryPhone: String? = null,
    val primaryName: String? = null,
    val elderDisplayName: String = "",
)

@HiltViewModel
class EmergencyViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
    private val careContactDao: CareContactDao,
) : ViewModel() {
    private val _uiState = MutableStateFlow(EmergencyUiState())
    val uiState: StateFlow<EmergencyUiState> = _uiState

    init {
        viewModelScope.launch {
            refreshPrimaryContact()
        }
    }

    private suspend fun refreshPrimaryContact(): Pair<String?, String?> {
        val session = sessionStore.sessionFlow.first()
        val elderId = session.activeElderId ?: return null to null
        val displayName = session.displayName.ifBlank { "Saathi Elder" }
        _uiState.value = _uiState.value.copy(elderDisplayName = displayName)

        val remoteContacts = runCatching { apiService.listCareContacts(elderId).items }.getOrNull()
        if (!remoteContacts.isNullOrEmpty()) {
            val entities = remoteContacts.map {
                CachedCareContactEntity(
                    id = it.id,
                    elderId = elderId,
                    name = it.name,
                    relationship = it.relationship,
                    phoneE164 = it.phoneE164,
                    priority = it.priority,
                    isPrimary = it.isPrimary,
                )
            }
            careContactDao.upsertAll(entities)
            val chosen = entities.firstOrNull { it.isPrimary } ?: entities.firstOrNull()
            _uiState.value = _uiState.value.copy(
                primaryPhone = chosen?.phoneE164,
                primaryName = chosen?.name,
            )
            return chosen?.phoneE164 to chosen?.name
        }

        val cached = careContactDao.getPrimaryContact(elderId)
        _uiState.value = _uiState.value.copy(
            primaryPhone = cached?.phoneE164,
            primaryName = cached?.name,
        )
        return cached?.phoneE164 to cached?.name
    }

    fun onSmsSentResult(resultCode: Int, errorCode: Int) {
        val phone = _uiState.value.primaryPhone ?: "emergency contact"
        val name = _uiState.value.primaryName ?: phone
        when (resultCode) {
            Activity.RESULT_OK -> {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "SMS delivered to carrier for $name ($phone).",
                    smsFailed = false,
                )
            }
            SmsManager.RESULT_ERROR_NO_SERVICE -> {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "SMS failed: No cellular network service. Use Call below.",
                    smsFailed = true,
                )
            }
            SmsManager.RESULT_ERROR_RADIO_OFF -> {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "SMS failed: Cellular radio/airplane mode is off.",
                    smsFailed = true,
                )
            }
            else -> {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "Carrier could not send SMS (result=$resultCode, err=$errorCode). Tap Send SMS App or Call below.",
                    smsFailed = true,
                )
            }
        }
    }

    fun dispatchSos(context: Context) {
        viewModelScope.launch {
            val session = sessionStore.sessionFlow.first()
            val elderId = session.activeElderId ?: return@launch
            val (phone, name) = refreshPrimaryContact()
            val elderName = session.displayName.ifBlank { "Saathi Elder" }

            var serverLiveDispatched = false
            val backendOk = try {
                val res = apiService.triggerEmergency(elderId, "sos_${UUID.randomUUID()}")
                serverLiveDispatched = res.dispatches.any { it.isLiveDispatch }
                _uiState.value = _uiState.value.copy(
                    triggeredEventId = res.id,
                    statusText = if (serverLiveDispatched) {
                        "Automatic SOS alert sent to ${name ?: phone ?: "your care contact"}!"
                    } else {
                        "Emergency alert recorded (${res.status})."
                    },
                    offlineFallbackRequired = false,
                )
                true
            } catch (_: Exception) {
                _uiState.value = _uiState.value.copy(
                    statusText = "Server unreachable. Sending cellular SOS directly.",
                    offlineFallbackRequired = true,
                )
                false
            }

            if (serverLiveDispatched) {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "Delivered via Saathi messaging gateway.",
                    smsFailed = false,
                )
                return@launch
            }

            if (phone.isNullOrBlank()) {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = "No emergency contact phone found. Add one in My Profile.",
                    smsFailed = true,
                )
                return@launch
            }

            val smsGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.SEND_SMS,
            ) == PackageManager.PERMISSION_GRANTED

            if (!smsGranted) {
                _uiState.value = _uiState.value.copy(
                    smsStatusText = if (backendOk) {
                        "SMS permission not granted on phone—tap Send via Messages or Call ${name ?: phone}."
                    } else {
                        "Grant SMS/Call permission or tap Call below immediately."
                    },
                    smsFailed = true,
                )
                return@launch
            }

            val message = "SAATHI SOS EMERGENCY: $elderName needs urgent help right now. Please call immediately."
            val sent = sendDirectEmergencySms(context = context, toPhone = phone, message = message)
            _uiState.value = _uiState.value.copy(
                smsStatusText = if (sent.isSuccess) {
                    "Sending SMS via SIM to ${name ?: "Emergency Contact"} ($phone)..."
                } else {
                    val errText = sent.exceptionOrNull()?.message.orEmpty()
                    if (errText.contains("getSmsMmsDisabled", ignoreCase = true) ||
                        sent.exceptionOrNull() is SecurityException
                    ) {
                        "Phone policy blocked automatic background SMS. Tap 'Send SOS SMS via Messages App' or Call ${name ?: phone} below."
                    } else {
                        "Could not send automatic SMS (${errText.ifBlank { "carrier unavailable" }}). Tap 'Send SOS SMS via Messages App' or Call below."
                    }
                },
                smsFailed = sent.isFailure,
            )
        }
    }
}

private fun sendDirectEmergencySms(
    context: Context,
    toPhone: String,
    message: String,
): Result<Unit> = runCatching {
    val subId = SmsManager.getDefaultSmsSubscriptionId()
    val sentIntent = PendingIntent.getBroadcast(
        context,
        1001,
        Intent(ACTION_SOS_SMS_SENT).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    Log.d(TAG_SOS, "Submitting direct SOS SMS to=$toPhone subId=$subId")

    val managers = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java)
            if (base != null) {
                if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    add(base.createForSubscriptionId(subId))
                }
                add(base)
            }
        }
        @Suppress("DEPRECATION")
        add(SmsManager.getDefault())
    }

    var lastError: Throwable? = null
    for (mgr in managers) {
        try {
            mgr.sendTextMessage(toPhone, null, message, sentIntent, null)
            return@runCatching
        } catch (t: Throwable) {
            Log.e(TAG_SOS, "SmsManager send attempt failed", t)
            lastError = t
        }
    }
    throw (lastError ?: IllegalStateException("SMS service unavailable"))
}

internal fun placeDirectPhoneCall(
    context: Context,
    phoneNumber: String,
    onRequestCallPermission: (String) -> Unit,
) {
    val hasCallPerm = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CALL_PHONE,
    ) == PackageManager.PERMISSION_GRANTED

    if (hasCallPerm) {
        val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phoneNumber"))
        context.startActivity(callIntent)
    } else {
        onRequestCallPermission(phoneNumber)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyScreen(
    onBack: () -> Unit,
    viewModel: EmergencyViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var countdown by remember { mutableIntStateOf(3) }
    var pendingCallNumber by remember { mutableStateOf<String?>(null) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val errCode = intent?.getIntExtra("errorCode", -1) ?: -1
                Log.d(TAG_SOS, "SOS SMS sent broadcast resultCode=$resultCode errorCode=$errCode")
                viewModel.onSmsSentResult(resultCode, errCode)
            }
        }
        val filter = IntentFilter(ACTION_SOS_SMS_SENT)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val sosPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val number = pendingCallNumber ?: return@rememberLauncherForActivityResult
        pendingCallNumber = null
        val action = if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL
        context.startActivity(Intent(action, Uri.parse("tel:$number")))
    }

    LaunchedEffect(Unit) {
        val missing = buildList {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.CALL_PHONE)
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.SEND_SMS)
            }
        }
        if (missing.isNotEmpty()) {
            sosPermissionsLauncher.launch(missing.toTypedArray())
        }
        while (countdown > 0) {
            delay(1000)
            countdown -= 1
        }
        viewModel.dispatchSos(context)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("🚨  Emergency Assistance", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(SaathiMetrics.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Status card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                shape = RoundedCornerShape(20.dp),
            ) {
                Column(
                    modifier = Modifier.padding(SaathiMetrics.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (countdown > 0) "⏱️  Alerting in $countdown seconds..." else "✅  " + state.statusText,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    state.smsStatusText?.let { smsMsg ->
                        Text(smsMsg, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }

            state.primaryPhone?.let { phone ->
                Button(
                    onClick = {
                        placeDirectPhoneCall(context, phone) { num ->
                            pendingCallNumber = num
                            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(SaathiMetrics.EmergencyButtonHeight),
                    shape = RoundedCornerShape(20.dp),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                ) {
                    Text("📞  Call ${state.primaryName ?: "Primary Contact"}", style = MaterialTheme.typography.titleMedium)
                }

                if (state.smsFailed) {
                    OutlinedButton(
                        onClick = {
                            val elderName = state.elderDisplayName.ifBlank { "Saathi Elder" }
                            val body = Uri.encode("SAATHI SOS EMERGENCY: $elderName needs urgent help right now. Please call immediately.")
                            val digits = phone.filter { it.isDigit() }
                            val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits?text=$body"))
                            context.startActivity(waIntent)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.MinTouchTarget),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("Send SOS via WhatsApp")
                    }

                    OutlinedButton(
                        onClick = {
                            val elderName = state.elderDisplayName.ifBlank { "Saathi Elder" }
                            val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
                                putExtra(
                                    "sms_body",
                                    "SAATHI SOS EMERGENCY: $elderName needs urgent help right now. Please call immediately.",
                                )
                            }
                            context.startActivity(smsIntent)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SaathiMetrics.MinTouchTarget),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("Send SOS SMS via Messages App")
                    }
                }
            }

            Button(
                onClick = {
                    placeDirectPhoneCall(context, "112") { num ->
                        pendingCallNumber = num
                        callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SaathiMetrics.EmergencyButtonHeight),
                shape = RoundedCornerShape(20.dp),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
            ) {
                Text("🚑  Call Emergency Services (112)", style = MaterialTheme.typography.titleMedium)
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SaathiMetrics.MinTouchTarget),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(if (countdown > 0) "Cancel SOS" else "Back to Home")
            }
        }
    }
}
