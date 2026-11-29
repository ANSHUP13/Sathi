package com.saathi.app.feature.companion

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.saathi.app.core.database.ReminderDao
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.CompanionSessionStartRequest
import com.saathi.app.core.network.CompanionTurnRequest
import com.saathi.app.core.network.EmergencyTransferDetailsDto
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.UpdateConsentRequest
import com.saathi.app.feature.emergency.placeDirectPhoneCall
import com.saathi.app.feature.reminders.ReminderAlarmScheduler
import com.saathi.app.ui.theme.SaathiMetrics
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException
import java.util.Locale
import javax.inject.Inject

data class CompanionChatMessage(
    val isFromElder: Boolean,
    val text: String,
    val intent: String? = null,
)

data class TalkToSaathiUiState(
    val sessionId: String? = null,
    val language: String = "hi-IN",
    val spokenLanguage: String = "hi-IN",
    val representativeName: String? = null,
    val representativePhoneE164: String? = null,
    val messages: List<CompanionChatMessage> = emptyList(),
    val lastSpokenText: String? = null,
    val speechSequence: Int = 0,
    val isConnecting: Boolean = false,
    val isSendingTurn: Boolean = false,
    val needsVoiceConsent: Boolean = false,
    val errorMessage: String? = null,
    val transferDetails: EmergencyTransferDetailsDto? = null,
)

@HiltViewModel
class TalkToSaathiViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
    private val reminderDao: ReminderDao,
    private val json: Json,
) : ViewModel() {

    private val _uiState = MutableStateFlow(TalkToSaathiUiState(isConnecting = true))
    val uiState: StateFlow<TalkToSaathiUiState> = _uiState
    private var activeSessionMode: String = "manual"
    private var activeReminderTitle: String? = null
    private var startedOnce: Boolean = false

    fun startSessionIfNeeded(sessionMode: String = "manual", reminderTitle: String? = null) {
        if (startedOnce) return
        startedOnce = true
        activeSessionMode = sessionMode
        activeReminderTitle = reminderTitle
        startSession(grantConsentFirst = false, sessionMode = sessionMode, reminderTitle = reminderTitle)
    }

    fun startSession(
        grantConsentFirst: Boolean = false,
        sessionMode: String = activeSessionMode,
        reminderTitle: String? = activeReminderTitle,
    ) {
        activeSessionMode = sessionMode
        activeReminderTitle = reminderTitle
        viewModelScope.launch {
            val session = sessionStore.sessionFlow.first()
            val elderId = session.activeElderId ?: return@launch
            _uiState.value = _uiState.value.copy(
                isConnecting = true,
                errorMessage = null,
                language = session.preferredLanguage,
            )
            try {
                if (grantConsentFirst) {
                    apiService.updateConsent(
                        elderId = elderId,
                        consentType = "ai_voice_calls",
                        request = UpdateConsentRequest(granted = true),
                    )
                }
                val started = apiService.startCompanionSession(
                    elderId = elderId,
                    request = CompanionSessionStartRequest(
                        language = session.preferredLanguage,
                        sessionMode = sessionMode,
                        reminderTitle = reminderTitle,
                    ),
                )
                _uiState.value = _uiState.value.copy(
                    sessionId = started.sessionId,
                    language = started.language,
                    spokenLanguage = started.language,
                    representativeName = started.representativeName,
                    representativePhoneE164 = started.representativePhoneE164,
                    messages = listOf(
                        CompanionChatMessage(
                            isFromElder = false,
                            text = started.greetingText,
                            intent = "greeting",
                        )
                    ),
                    lastSpokenText = started.greetingText,
                    speechSequence = _uiState.value.speechSequence + 1,
                    isConnecting = false,
                    needsVoiceConsent = false,
                    errorMessage = null,
                )
            } catch (e: HttpException) {
                val rawBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                val errCode = extractApiField(rawBody, "code")
                val errMsg = extractApiField(rawBody, "message")
                if (!grantConsentFirst && e.code() == 403 && (errCode == "CONSENT_REQUIRED" || rawBody.isNullOrBlank())) {
                    _uiState.value = _uiState.value.copy(
                        isConnecting = false,
                        needsVoiceConsent = true,
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        isConnecting = false,
                        needsVoiceConsent = false,
                        errorMessage = errMsg ?: "Could not connect (${e.code()})",
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isConnecting = false,
                    errorMessage = e.message ?: "Unable to connect to Saathi",
                )
            }
        }
    }

    fun setSpokenLanguage(langCode: String) {
        _uiState.value = _uiState.value.copy(language = langCode, spokenLanguage = langCode)
    }

    fun sendUserQuery(rawText: String) {
        val text = rawText.trim()
        val sessionId = _uiState.value.sessionId
        if (text.isBlank() || sessionId.isNullOrBlank() || _uiState.value.isSendingTurn) return

        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId ?: return@launch
            _uiState.value = _uiState.value.copy(
                messages = _uiState.value.messages + CompanionChatMessage(isFromElder = true, text = text),
                isSendingTurn = true,
                errorMessage = null,
            )
            try {
                val res = apiService.sendCompanionTurn(
                    elderId = elderId,
                    sessionId = sessionId,
                    request = CompanionTurnRequest(
                        userText = text,
                        language = _uiState.value.language,
                    ),
                )
                res.completedReminderIds.forEach { reminderId ->
                    ReminderAlarmScheduler.acknowledgeAndCancel(appContext, reminderId)
                    reminderDao.updateStatus(reminderId, "completed")
                }
                _uiState.value = _uiState.value.copy(
                    messages = _uiState.value.messages + CompanionChatMessage(
                        isFromElder = false,
                        text = res.replyText,
                        intent = res.intent,
                    ),
                    spokenLanguage = res.detectedLanguage ?: _uiState.value.language,
                    lastSpokenText = res.replyText,
                    speechSequence = _uiState.value.speechSequence + 1,
                    isSendingTurn = false,
                    transferDetails = res.transferDetails ?: _uiState.value.transferDetails,
                )
            } catch (e: HttpException) {
                val rawBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
                val errMsg = extractApiField(rawBody, "message")
                _uiState.value = _uiState.value.copy(
                    isSendingTurn = false,
                    errorMessage = errMsg ?: "Request failed (${e.code()})",
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSendingTurn = false,
                    errorMessage = e.message ?: "Network error",
                )
            }
        }
    }

    fun endConversation(onEnded: () -> Unit) {
        viewModelScope.launch {
            val elderId = sessionStore.sessionFlow.first().activeElderId
            val sessionId = _uiState.value.sessionId
            if (!elderId.isNullOrBlank() && !sessionId.isNullOrBlank()) {
                runCatching { apiService.endCompanionSession(elderId, sessionId) }
            }
            onEnded()
        }
    }

    private fun extractApiField(rawBody: String?, field: String): String? {
        if (rawBody.isNullOrBlank()) return null
        return runCatching {
            json.parseToJsonElement(rawBody)
                .jsonObject["error"]?.jsonObject?.get(field)?.jsonPrimitive?.content
        }.getOrNull()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TalkToSaathiScreen(
    onBack: () -> Unit,
    sessionMode: String = "manual",
    reminderTitle: String? = null,
    viewModel: TalkToSaathiViewModel = hiltViewModel(),
) {
    LaunchedEffect(sessionMode, reminderTitle) {
        viewModel.startSessionIfNeeded(sessionMode, reminderTitle)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val listState = rememberLazyListState()

    var draftText by remember { mutableStateOf("") }
    var showTextComposer by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isCallEnding by remember { mutableStateOf(false) }
    var isListening by remember { mutableStateOf(false) }
    var isTtsSpeaking by remember { mutableStateOf(false) }
    var listenRestartTick by remember { mutableIntStateOf(0) }
    var callDurationSeconds by remember { mutableIntStateOf(0) }
    var voiceNotice by remember { mutableStateOf<String?>(null) }
    var livePartialText by remember { mutableStateOf("") }
    var lastTtsEndElapsedMs by remember { mutableStateOf(0L) }
    var pendingCallNumber by remember { mutableStateOf<String?>(null) }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val number = pendingCallNumber ?: return@rememberLauncherForActivityResult
        pendingCallNumber = null
        val action = if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL
        context.startActivity(Intent(action, Uri.parse("tel:$number")))
    }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val companionPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO]
            ?: (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED)
        hasMicPermission = micGranted
        if (micGranted) {
            voiceNotice = null
            listenRestartTick++
        } else {
            showTextComposer = true
            voiceNotice = "Microphone permission declined. Tap Keyboard or grant mic permission for live voice."
        }
    }

    // Request mic + phone-call permissions as soon as live call connects so emergency auto-call needs no prompt later
    LaunchedEffect(state.sessionId, state.needsVoiceConsent) {
        if (state.sessionId != null && !state.needsVoiceConsent) {
            val missing = buildList {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.RECORD_AUDIO)
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.CALL_PHONE)
                }
            }
            if (missing.isNotEmpty()) {
                companionPermissionsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    // Live call timer
    LaunchedEffect(state.sessionId, state.transferDetails, isCallEnding) {
        if (state.sessionId != null && state.transferDetails == null && !isCallEnding) {
            while (true) {
                delay(1000)
                callDurationSeconds++
            }
        }
    }

    // Auto-scroll conversation list when new messages arrive
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    val ttsRef = remember { mutableStateOf<TextToSpeech?>(null) }
    val ttsReady = remember { mutableStateOf(false) }

    // Enable hardware Acoustic Echo Cancellation (AEC) like a real voice call
    DisposableEffect(context) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val prevMode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        @Suppress("DEPRECATION")
        val prevSpeaker = audioManager?.isSpeakerphoneOn ?: false
        runCatching {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager?.isSpeakerphoneOn = true
        }
        onDispose {
            runCatching {
                audioManager?.mode = prevMode
                @Suppress("DEPRECATION")
                audioManager?.isSpeakerphoneOn = prevSpeaker
            }
        }
    }

    DisposableEffect(context) {
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post { isTtsSpeaking = true }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            lastTtsEndElapsedMs = System.currentTimeMillis()
                            isTtsSpeaking = false
                            listenRestartTick++
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            lastTtsEndElapsedMs = System.currentTimeMillis()
                            isTtsSpeaking = false
                            listenRestartTick++
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post {
                            lastTtsEndElapsedMs = System.currentTimeMillis()
                            isTtsSpeaking = false
                            listenRestartTick++
                        }
                    }
                })
                ttsReady.value = true
            }
        }
        ttsRef.value = engine
        onDispose {
            engine.stop()
            engine.shutdown()
        }
    }

    val recognizerAvailable = remember(context) { SpeechRecognizer.isRecognitionAvailable(context) }
    val speechRecognizer = remember(context) {
        if (recognizerAvailable) SpeechRecognizer.createSpeechRecognizer(context) else null
    }

    DisposableEffect(speechRecognizer) {
        onDispose {
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
        }
    }

    // Speak every new Saathi turn automatically while keeping the mic continuously open (hardware AEC cancels echo)
    LaunchedEffect(state.speechSequence, ttsReady.value) {
        val textToSpeak = state.lastSpokenText
        val engine = ttsRef.value
        if (ttsReady.value && engine != null && !textToSpeak.isNullOrBlank() && !isCallEnding) {
            isTtsSpeaking = true
            engine.setSpeechRate(1.02f)
            val locale = Locale.forLanguageTag(state.spokenLanguage)
            val langResult = engine.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.US
            }
            val utteranceId = "saathi_${state.speechSequence}"
            val spokenResult = engine.speak(textToSpeak, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (spokenResult != TextToSpeech.SUCCESS) {
                isTtsSpeaking = false
                listenRestartTick++
            }
        }
    }

    // Continuous full-duplex listening loop (mic stays open like a phone call)
    val shouldListen =
        state.sessionId != null &&
            !state.needsVoiceConsent &&
            !isMuted &&
            !isCallEnding &&
            state.transferDetails == null &&
            hasMicPermission &&
            speechRecognizer != null

    LaunchedEffect(shouldListen, listenRestartTick, state.language) {
        if (!shouldListen) {
            if (isListening) {
                speechRecognizer?.cancel()
                isListening = false
            }
            return@LaunchedEffect
        }
        val recognizer = speechRecognizer ?: return@LaunchedEffect
        delay(80)
        if (isCallEnding || isMuted || state.transferDetails != null) {
            return@LaunchedEffect
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                voiceNotice = null
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                livePartialText = ""
                if (!isCallEnding && !isMuted && state.transferDetails == null) {
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        isListening = false
                        hasMicPermission = false
                        voiceNotice = "Microphone permission needed for live voice."
                    } else {
                        val restartDelayMs = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 450L else 100L
                        mainHandler.postDelayed({ listenRestartTick++ }, restartDelayMs)
                    }
                } else {
                    isListening = false
                }
            }

            override fun onResults(results: Bundle?) {
                livePartialText = ""
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    if (isTtsSpeaking && isLikelyEchoOfSaathi(spoken, state.lastSpokenText)) {
                        if (!isCallEnding && !isMuted && state.transferDetails == null) {
                            listenRestartTick++
                        }
                        return
                    }
                    if (isTtsSpeaking) {
                        runCatching { ttsRef.value?.stop() }
                        isTtsSpeaking = false
                    }
                    viewModel.sendUserQuery(spoken)
                }
                if (!isCallEnding && !isMuted && state.transferDetails == null) {
                    listenRestartTick++
                } else {
                    isListening = false
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isBlank()) return
                if (isTtsSpeaking) {
                    val wordCount = partial.split(Regex("\\s+")).count { it.isNotBlank() }
                    if (wordCount >= 2 && !isLikelyEchoOfSaathi(partial, state.lastSpokenText)) {
                        runCatching { ttsRef.value?.stop() }
                        isTtsSpeaking = false
                        livePartialText = partial
                    }
                } else {
                    livePartialText = partial
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, state.language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
        }
        isListening = true
        runCatching { recognizer.startListening(intent) }.onFailure {
            isListening = false
            showTextComposer = true
            voiceNotice = "Speech recognition unavailable here. You can use the keyboard below."
        }
    }

    fun cutCall() {
        isCallEnding = true
        isListening = false
        isTtsSpeaking = false
        runCatching { speechRecognizer?.cancel() }
        runCatching { ttsRef.value?.stop() }
        viewModel.endConversation(onBack)
    }

    var autoCallTriggered by remember(state.transferDetails?.emergencyEventId) { mutableStateOf(false) }
    var autoCallCancelled by remember(state.transferDetails?.emergencyEventId) { mutableStateOf(false) }
    var autoCallCountdown by remember(state.transferDetails?.emergencyEventId) { mutableIntStateOf(0) }

    LaunchedEffect(state.transferDetails?.emergencyEventId) {
        val transfer = state.transferDetails ?: return@LaunchedEffect
        val phone = transfer.representativePhoneE164?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (autoCallTriggered || autoCallCancelled || isCallEnding) return@LaunchedEffect

        // Let Saathi finish speaking its urgent reassurance before switching to the phone dialer
        delay(400)
        var waitedMs = 0
        while (isTtsSpeaking && waitedMs < 6000 && !isCallEnding && !autoCallCancelled) {
            delay(200)
            waitedMs += 200
        }
        if (isCallEnding || autoCallCancelled || autoCallTriggered) return@LaunchedEffect

        for (sec in 2 downTo 1) {
            if (isCallEnding || autoCallCancelled || autoCallTriggered) {
                autoCallCountdown = 0
                return@LaunchedEffect
            }
            autoCallCountdown = sec
            delay(1000)
        }
        autoCallCountdown = 0
        if (isCallEnding || autoCallCancelled || autoCallTriggered) return@LaunchedEffect

        autoCallTriggered = true
        isListening = false
        isTtsSpeaking = false
        runCatching { speechRecognizer?.cancel() }
        runCatching { ttsRef.value?.stop() }
        placeDirectPhoneCall(context, phone) { num ->
            pendingCallNumber = num
            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
        }
    }

    if (state.needsVoiceConsent) {
        AlertDialog(
            onDismissRequest = { cutCall() },
            title = { Text("Allow AI Voice Calls?") },
            text = {
                Text(
                    "Saathi AI needs your consent to talk with you live and escalate urgent issues or emergencies to your human caretaker.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                Button(onClick = { viewModel.startSession(grantConsentFirst = true) }) {
                    Text("Allow & Start Call")
                }
            },
            dismissButton = {
                TextButton(onClick = { cutCall() }) {
                    Text("Not Now")
                }
            },
        )
    }

    val mins = callDurationSeconds / 60
    val secs = callDurationSeconds % 60
    val timerText = String.format(Locale.US, "%02d:%02d", mins, secs)
    val callStatusLabel = when {
        state.isConnecting -> "Connecting call..."
        state.transferDetails != null -> "Transferred to Human Caretaker"
        state.isSendingTurn -> "Saathi is thinking..."
        isTtsSpeaking -> "Saathi is speaking..."
        isMuted -> "Microphone Muted"
        isListening -> "Listening live... speak anytime"
        !hasMicPermission -> "Tap Mic or allow audio permission"
        !recognizerAvailable -> "Voice recognizer unavailable (use keyboard)"
        else -> "Live Call Active"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .padding(SaathiMetrics.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Active Phone Call Header
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (state.transferDetails != null) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primary
                },
            ),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "🙏  Saathi • Live",
                        style = MaterialTheme.typography.headlineSmall,
                        color = if (state.transferDetails != null) MaterialTheme.colorScheme.onErrorContainer else androidx.compose.ui.graphics.Color.White,
                    )
                    Text(
                        timerText,
                        style = MaterialTheme.typography.titleLarge,
                        color = if (state.transferDetails != null) MaterialTheme.colorScheme.onErrorContainer else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f),
                    )
                }
                Text(
                    callStatusLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (state.transferDetails != null) MaterialTheme.colorScheme.onErrorContainer else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f),
                )
                state.representativeName?.let { rep ->
                    Text(
                        "Human backup: $rep" + (state.representativePhoneE164?.let { " ($it)" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.transferDetails != null) MaterialTheme.colorScheme.onErrorContainer else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f),
                    )
                }
            }
        }

        // Language chips for hands-free STT/TTS
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "Hindi" to "hi-IN",
                "English" to "en-IN",
                "Bhojpuri" to "bho-IN",
                "Marathi" to "mr-IN",
                "Tamil" to "ta-IN",
            ).forEach { (langLabel, langCode) ->
                FilterChip(
                    selected = state.language == langCode,
                    onClick = {
                        viewModel.setSpokenLanguage(langCode)
                        listenRestartTick++
                    },
                    label = { Text("Speak: $langLabel") },
                )
            }
        }

        // Emergency / Serious Grievance Human Transfer Card
        state.transferDetails?.let { transfer ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "ESCALATED — TRANSFERRED TO HUMAN CARETAKER",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        "Caretaker: ${transfer.representativeName}" +
                            (transfer.representativeRelationship?.let { " ($it)" } ?: ""),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    transfer.representativePhoneE164?.let { phone ->
                        Text(
                            "Phone: $phone • Alerted contacts: ${transfer.dispatchedContactsCount}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    Text(
                        "Shared Details:\n${transfer.handoffSummaryText}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    transfer.representativePhoneE164?.let { phone ->
                        val autoCallMessage = when {
                            autoCallCancelled -> "Auto-call cancelled. Tap below anytime to call."
                            autoCallTriggered -> "Calling ${transfer.representativeName} ($phone) automatically..."
                            autoCallCountdown > 0 -> "Automatically calling ${transfer.representativeName} in ${autoCallCountdown}s..."
                            else -> "Connecting you directly to ${transfer.representativeName}..."
                        }
                        Text(
                            autoCallMessage,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Button(
                            onClick = {
                                autoCallTriggered = true
                                autoCallCountdown = 0
                                runCatching { speechRecognizer?.cancel() }
                                runCatching { ttsRef.value?.stop() }
                                placeDirectPhoneCall(context, phone) { num ->
                                    pendingCallNumber = num
                                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().height(SaathiMetrics.MinTouchTarget),
                        ) {
                            Text("Call ${transfer.representativeName} ($phone)")
                        }
                        if (!autoCallTriggered && !autoCallCancelled) {
                            OutlinedButton(
                                onClick = {
                                    autoCallCancelled = true
                                    autoCallCountdown = 0
                                },
                                modifier = Modifier.fillMaxWidth().height(SaathiMetrics.MinTouchTarget),
                            ) {
                                Text("Cancel Auto-Call")
                            }
                        }
                    }
                }
            }
        }

        // Scrollable live conversation transcript
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.messages) { msg ->
                val isUser = msg.isFromElder
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(0.85f),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isUser) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(
                            topStart = 18.dp,
                            topEnd = 18.dp,
                            bottomStart = if (isUser) 18.dp else 4.dp,
                            bottomEnd = if (isUser) 4.dp else 18.dp,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                if (isUser) "You" else "🙏 Saathi",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(msg.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            if (livePartialText.isNotBlank()) {
                item(key = "live_partial_bubble") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(0.85f),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            ),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(
                                topStart = 18.dp,
                                topEnd = 18.dp,
                                bottomStart = 18.dp,
                                bottomEnd = 4.dp,
                            ),
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    "You (speaking...)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(livePartialText, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }

        state.errorMessage?.let { err ->
            Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        voiceNotice?.let { note ->
            Text(note, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyMedium)
        }

        // Optional text composer (toggled via Keyboard button for quiet testing)
        if (showTextComposer) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "Feeling lonely" to "I feel very lonely and upset today, nobody talks to me",
                    "Grievance (Hinglish)" to "Mujhe aaj kisi ne khana nahi diya aur bahut bura laga",
                    "Emergency: Chest pain" to "I fell down and have chest pain, please help",
                ).forEach { (chipLabel, queryText) ->
                    AssistChip(
                        onClick = { viewModel.sendUserQuery(queryText) },
                        label = { Text(chipLabel) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    label = { Text("Type message") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                Button(
                    onClick = {
                        val toSend = draftText
                        draftText = ""
                        viewModel.sendUserQuery(toSend)
                    },
                    enabled = state.sessionId != null && draftText.isNotBlank() && !state.isSendingTurn,
                    modifier = Modifier.height(SaathiMetrics.MinTouchTarget),
                ) {
                    Text("Send")
                }
            }
        }

        // Phone-call bottom control bar: Mute | End (Cut) Call | Keyboard
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    if (!hasMicPermission) {
                        companionPermissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    } else {
                        isMuted = !isMuted
                        if (!isMuted) listenRestartTick++
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(SaathiMetrics.EmergencyButtonHeight),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            ) {
                Icon(
                    imageVector = if (isMuted || !hasMicPermission) Icons.Default.MicOff else Icons.Default.Mic,
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                )
                Spacer(Modifier.width(6.dp))
                Text(if (isMuted) "Unmute" else "Mute")
            }

            Button(
                onClick = { cutCall() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .weight(1.3f)
                    .height(SaathiMetrics.EmergencyButtonHeight),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.CallEnd,
                    contentDescription = "Cut Call",
                )
                Spacer(Modifier.width(8.dp))
                Text("End Call", style = MaterialTheme.typography.titleMedium)
            }

            OutlinedButton(
                onClick = { showTextComposer = !showTextComposer },
                modifier = Modifier
                    .weight(0.9f)
                    .height(SaathiMetrics.EmergencyButtonHeight),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Keyboard,
                    contentDescription = "Keyboard",
                )
                Spacer(Modifier.width(6.dp))
                Text("Type")
            }
        }
    }
}

private fun normalizePhonetic(input: String): String {
    val devanagariMap = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ं' to "n", 'ँ' to "n", 'ः' to "h",
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'ड़' to "d", 'ढ़' to "dh", 'ज़' to "z", 'फ़' to "f", 'क़' to "k", 'ख़' to "kh", 'ग़' to "g",
        '्' to "",
    )
    val sb = StringBuilder(input.length)
    for (ch in input.lowercase(Locale.ROOT)) {
        val mapped = devanagariMap[ch]
        if (mapped != null) {
            sb.append(mapped)
        } else if (ch.isLetterOrDigit() || ch.isWhitespace()) {
            sb.append(ch)
        } else {
            sb.append(' ')
        }
    }
    return sb.toString()
        .replace("aa", "a")
        .replace("ee", "i")
        .replace("oo", "u")
        .replace("sh", "s")
        .replace("w", "v")
        .replace(Regex("\\s+"), " ")
        .trim()
}

private fun isLikelyEchoOfSaathi(spoken: String, saathiText: String?): Boolean {
    if (saathiText.isNullOrBlank()) return false
    val normSpoken = normalizePhonetic(spoken)
    val normSaathi = normalizePhonetic(saathiText)
    if (normSpoken.isBlank() || normSaathi.isBlank()) return false
    if (normSaathi.contains(normSpoken)) return true
    val spokenWords = normSpoken.split(" ").filter { it.length > 1 }
    if (spokenWords.isEmpty()) return true
    val saathiWords = normSaathi.split(" ").toSet()
    val overlap = spokenWords.count { sw ->
        sw in saathiWords || saathiWords.any { it.startsWith(sw) || sw.startsWith(it) }
    }
    // If >= 40% of spoken words match what Saathi is saying, treat it as speaker echo
    return overlap * 10 >= spokenWords.size * 4
}
