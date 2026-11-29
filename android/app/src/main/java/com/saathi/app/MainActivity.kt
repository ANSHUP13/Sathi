package com.saathi.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import com.saathi.app.feature.auth.AuthScreen
import com.saathi.app.feature.companion.TalkToSaathiScreen
import com.saathi.app.feature.conversations.PastConversationsScreen
import com.saathi.app.feature.elder_home.ElderHomeScreen
import com.saathi.app.feature.emergency.EmergencyScreen
import com.saathi.app.feature.family_home.FamilyHomeScreen
import com.saathi.app.feature.settings.SettingsScreen
import com.saathi.app.feature.setup.SetupSaathiScreen
import com.saathi.app.ui.theme.SaathiTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SessionViewModel @Inject constructor(
    private val sessionStore: SessionStore,
) : ViewModel() {
    val session: StateFlow<UserSession> = sessionStore.sessionFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        UserSession(),
    )

    fun signOut() {
        viewModelScope.launch { sessionStore.clear() }
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN_PROACTIVE_CHECKIN = "open_proactive_checkin"
        const val EXTRA_REMINDER_CALL_TITLE = "reminder_call_title"
    }

    private val openProactiveCheckinState = mutableStateOf(false)
    private val reminderCallTitleState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openProactiveCheckinState.value =
            intent?.getBooleanExtra(EXTRA_OPEN_PROACTIVE_CHECKIN, false) == true
        reminderCallTitleState.value = intent?.getStringExtra(EXTRA_REMINDER_CALL_TITLE)
        setContent {
            val openCheckin by openProactiveCheckinState
            val reminderTitle by reminderCallTitleState
            SaathiRoot(
                openProactiveCheckin = openCheckin,
                reminderCallTitle = reminderTitle,
                onConsumedProactiveCheckin = {
                    openProactiveCheckinState.value = false
                    reminderCallTitleState.value = null
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val rTitle = intent.getStringExtra(EXTRA_REMINDER_CALL_TITLE)
        if (!rTitle.isNullOrBlank()) {
            reminderCallTitleState.value = rTitle
        } else if (intent.getBooleanExtra(EXTRA_OPEN_PROACTIVE_CHECKIN, false)) {
            openProactiveCheckinState.value = true
        }
    }
}

@Composable
fun SaathiRoot(
    openProactiveCheckin: Boolean = false,
    reminderCallTitle: String? = null,
    onConsumedProactiveCheckin: () -> Unit = {},
    sessionViewModel: SessionViewModel = hiltViewModel(),
) {
    val session by sessionViewModel.session.collectAsStateWithLifecycle()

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
