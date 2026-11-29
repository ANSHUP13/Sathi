package com.saathi.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.datastore.UserSession
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.sync.SaathiBackgroundMonitorService
import com.saathi.app.feature.auth.AuthScreen
import com.saathi.app.feature.companion.CheckinCallScheduler
import com.saathi.app.feature.companion.TalkToSaathiScreen
import com.saathi.app.feature.conversations.PastConversationsScreen
import com.saathi.app.feature.elder_home.ElderHomeScreen
import com.saathi.app.feature.emergency.EmergencyScreen
import com.saathi.app.feature.emergency.SosAlertEscalationScheduler
import com.saathi.app.feature.family_home.FamilyHomeScreen
import com.saathi.app.feature.settings.SettingsScreen
import com.saathi.app.feature.setup.SetupSaathiScreen
import com.saathi.app.ui.theme.SaathiTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

@HiltViewModel
class SessionViewModel @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: SaathiApiService,
) : ViewModel() {
    val session: StateFlow<UserSession> = sessionStore.sessionFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        UserSession(),
    )

    fun signOut() {
        viewModelScope.launch { sessionStore.clear() }
    }

    fun acknowledgeSos(context: Context, elderId: String, eventId: String, notifId: String) {
        SosAlertEscalationScheduler.clearAndCancel(context)
        viewModelScope.launch {
            if (elderId.isNotBlank() && eventId.isNotBlank()) {
                runCatching { apiService.acknowledgeEmergencyEvent(elderId, eventId) }
            }
            if (notifId.isNotBlank()) {
                runCatching { apiService.acknowledgeNotification(notifId) }
            }
        }
    }

    suspend fun pollCaretakerSosAlerts(context: Context) {
        runCatching {
            val notifications = apiService.listNotifications(limit = 10).items
            val activeSos = notifications.firstOrNull {
                it.notificationType == "sos_alert" && it.acknowledgedAt == null
            }
            if (activeSos != null) {
                val payload = activeSos.payloadJson
                val eventId = payload["emergency_event_id"]?.jsonPrimitive?.content ?: activeSos.id
                val elderId = payload["elder_user_id"]?.jsonPrimitive?.content ?: ""
                val elderName = payload["elder_name"]?.jsonPrimitive?.content ?: "Saathi Elder"
                val elderPhone = payload["elder_phone"]?.jsonPrimitive?.content
                SosAlertEscalationScheduler.onActiveSosDetected(
                    context = context,
                    eventId = eventId,
                    notifId = activeSos.id,
                    elderId = elderId,
                    elderName = elderName,
                    elderPhone = elderPhone,
                    body = activeSos.body,
                )
            } else {
                SosAlertEscalationScheduler.clearAndCancel(context)
            }
        }
    }

    suspend fun pollElderCheckinCalls(context: Context) {
        runCatching {
            val notifications = apiService.listNotifications(limit = 10).items
            val pendingCheckin = notifications.firstOrNull {
                it.notificationType == "ai_checkin_call" && it.acknowledgedAt == null
            } ?: return@runCatching
            runCatching { apiService.acknowledgeNotification(pendingCheckin.id) }
            CheckinCallScheduler.showIncomingCheckinCall(context)
        }
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN_PROACTIVE_CHECKIN = "open_proactive_checkin"
        const val EXTRA_REMINDER_CALL_TITLE = "reminder_call_title"
        const val EXTRA_ACK_SOS_EVENT_ID = "ack_sos_event_id"
        const val EXTRA_ACK_SOS_ELDER_ID = "ack_sos_elder_id"
        const val EXTRA_ACK_SOS_NOTIF_ID = "ack_sos_notif_id"
    }

    private val openProactiveCheckinState = mutableStateOf(false)
    private val reminderCallTitleState = mutableStateOf<String?>(null)
    private val ackSosTripleState = mutableStateOf<Triple<String, String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntentExtras(intent)
        setContent {
            val openCheckin by openProactiveCheckinState
            val reminderTitle by reminderCallTitleState
            val ackSosTriple by ackSosTripleState
            SaathiRoot(
                openProactiveCheckin = openCheckin,
                reminderCallTitle = reminderTitle,
                ackSosTriple = ackSosTriple,
                onConsumedAckSos = { ackSosTripleState.value = null },
                onConsumedProactiveCheckin = {
                    openProactiveCheckinState.value = false
                    reminderCallTitleState.value = null
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        val ackEventId = intent?.getStringExtra(EXTRA_ACK_SOS_EVENT_ID)
        if (!ackEventId.isNullOrBlank()) {
            ackSosTripleState.value = Triple(
                intent.getStringExtra(EXTRA_ACK_SOS_ELDER_ID) ?: "",
                ackEventId,
                intent.getStringExtra(EXTRA_ACK_SOS_NOTIF_ID) ?: "",
            )
            return
        }
        val rTitle = intent?.getStringExtra(EXTRA_REMINDER_CALL_TITLE)
        if (!rTitle.isNullOrBlank()) {
            reminderCallTitleState.value = rTitle
        } else if (intent?.getBooleanExtra(EXTRA_OPEN_PROACTIVE_CHECKIN, false) == true) {
            openProactiveCheckinState.value = true
        }
    }
}

@Composable
fun SaathiRoot(
    openProactiveCheckin: Boolean = false,
    reminderCallTitle: String? = null,
    ackSosTriple: Triple<String, String, String>? = null,
    onConsumedAckSos: () -> Unit = {},
    onConsumedProactiveCheckin: () -> Unit = {},
    sessionViewModel: SessionViewModel = hiltViewModel(),
) {
    val session by sessionViewModel.session.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(ackSosTriple) {
        val triple = ackSosTriple ?: return@LaunchedEffect
        sessionViewModel.acknowledgeSos(context, triple.first, triple.second, triple.third)
        onConsumedAckSos()
    }

    LaunchedEffect(session.accessToken, session.accountType) {
        if (!session.accessToken.isNullOrBlank()) {
            SaathiBackgroundMonitorService.start(context)
        } else {
            SaathiBackgroundMonitorService.stop(context)
        }
        if (!session.accessToken.isNullOrBlank() && session.accountType == "caretaker") {
            while (true) {
                sessionViewModel.pollCaretakerSosAlerts(context)
                delay(10_000L)
            }
        } else if (!session.accessToken.isNullOrBlank() && session.accountType == "elder") {
            while (true) {
                sessionViewModel.pollElderCheckinCalls(context)
                delay(10_000L)
            }
        }
    }

    SaathiTheme(fontScale = session.fontScale) {
        if (session.accessToken.isNullOrBlank()) {
            AuthScreen()
        } else if (session.accountType == "elder" && !session.setupCompleted) {
            SetupSaathiScreen(onSetupCompleted = {})
        } else {
            val navController = rememberNavController()
            val startRoute = if (session.accountType == "caretaker") "family_home" else "elder_home"

            LaunchedEffect(openProactiveCheckin, reminderCallTitle, session.accountType) {
                if (session.accountType == "elder" && !reminderCallTitle.isNullOrBlank()) {
                    val encoded = Uri.encode(reminderCallTitle)
                    onConsumedProactiveCheckin()
                    navController.navigate("talk_to_saathi/reminder_call?reminderTitle=$encoded") {
                        launchSingleTop = true
                    }
                } else if (openProactiveCheckin && session.accountType == "elder") {
                    onConsumedProactiveCheckin()
                    navController.navigate("talk_to_saathi/proactive_checkin") {
                        launchSingleTop = true
                    }
                }
            }

            NavHost(navController = navController, startDestination = startRoute) {
                composable("elder_home") {
                    ElderHomeScreen(
                        onOpenCompanion = { navController.navigate("talk_to_saathi/manual") },
                        onOpenEmergency = { navController.navigate("emergency") },
                        onOpenProfile = { navController.navigate("elder_setup") },
                        onOpenSettings = { navController.navigate("settings") },
                        onOpenConversations = { navController.navigate("conversations") },
                    )
                }
                composable(
                    route = "talk_to_saathi/{mode}?reminderTitle={reminderTitle}",
                    arguments = listOf(
                        navArgument("mode") { type = NavType.StringType },
                        navArgument("reminderTitle") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
                ) { backStackEntry ->
                    val mode = backStackEntry.arguments?.getString("mode") ?: "manual"
                    val rTitle = backStackEntry.arguments?.getString("reminderTitle")
                    TalkToSaathiScreen(
                        onBack = { navController.popBackStack() },
                        sessionMode = mode,
                        reminderTitle = rTitle,
                    )
                }
                composable("family_home") {
                    FamilyHomeScreen(
                        onOpenConversations = { navController.navigate("conversations") },
                        onSignOut = { sessionViewModel.signOut() },
                    )
                }
                composable("emergency") {
                    EmergencyScreen(onBack = { navController.popBackStack() })
                }
                composable("settings") {
                    SettingsScreen(
                        onEditSetup = { navController.navigate("elder_setup") },
                        onBack = { navController.popBackStack() },
                    )
                }
                composable("elder_setup") {
                    SetupSaathiScreen(
                        isEditingExisting = true,
                        onSetupCompleted = { navController.popBackStack() },
                        onCancel = { navController.popBackStack() },
                    )
                }
                composable("conversations") {
                    PastConversationsScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    }
}
