package com.saathi.app.feature.companion

import android.app.KeyguardManager
import android.content.Intent
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.saathi.app.MainActivity
import com.saathi.app.feature.emergency.SosAlertEscalationScheduler
import com.saathi.app.feature.reminders.ReminderAlarmScheduler
import com.saathi.app.ui.theme.SaathiTheme

class IncomingSaathiCallActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CALL_HEADLINE = "extra_call_headline"
        const val EXTRA_CALL_SUBTITLE = "extra_call_subtitle"
        const val EXTRA_REMINDER_TITLE = "extra_reminder_title"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
        const val EXTRA_SOS_EVENT_ID = "extra_sos_event_id"
        const val EXTRA_SOS_ELDER_ID = "extra_sos_elder_id"
        const val EXTRA_SOS_NOTIF_ID = "extra_sos_notif_id"
        const val EXTRA_SOS_ELDER_NAME = "extra_sos_elder_name"
        const val EXTRA_SOS_ELDER_PHONE = "extra_sos_elder_phone"
    }

    private var ringtone: Ringtone? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(KeyguardManager::class.java)
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
        }

        val headline = intent?.getStringExtra(EXTRA_CALL_HEADLINE)
            ?: "Incoming Saathi Check-In Call"
        val subtitle = intent?.getStringExtra(EXTRA_CALL_SUBTITLE)
            ?: "3-Hour Wellness Check-In\nTabiyat, Dawa aur Khana poochhne ke liye"
        val reminderTitle = intent?.getStringExtra(EXTRA_REMINDER_TITLE)
        val reminderId = intent?.getStringExtra(EXTRA_REMINDER_ID)
        val sosEventId = intent?.getStringExtra(EXTRA_SOS_EVENT_ID)
        val sosElderId = intent?.getStringExtra(EXTRA_SOS_ELDER_ID)
        val sosNotifId = intent?.getStringExtra(EXTRA_SOS_NOTIF_ID)

        startRingtone()

        setContent {
            SaathiTheme {
                IncomingCallUi(
                    headline = headline,
                    subtitle = subtitle,
                    onAnswer = {
                        stopRingtone()
                        if (!sosEventId.isNullOrBlank()) {
                            SosAlertEscalationScheduler.clearAndCancel(this)
                        }
                        val openIntent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            if (!sosEventId.isNullOrBlank()) {
                                putExtra(MainActivity.EXTRA_ACK_SOS_EVENT_ID, sosEventId)
                                putExtra(MainActivity.EXTRA_ACK_SOS_ELDER_ID, sosElderId ?: "")
                                putExtra(MainActivity.EXTRA_ACK_SOS_NOTIF_ID, sosNotifId ?: "")
                            } else if (!reminderTitle.isNullOrBlank()) {
                                putExtra(MainActivity.EXTRA_REMINDER_CALL_TITLE, reminderTitle)
                            } else {
                                putExtra(MainActivity.EXTRA_OPEN_PROACTIVE_CHECKIN, true)
                            }
                        }
                        startActivity(openIntent)
                        finish()
                    },
                    onDecline = {
                        stopRingtone()
                        finish()
                    },
                )
            }
        }
    }

    private fun startRingtone() {
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringtone = RingtoneManager.getRingtone(applicationContext, uri)?.apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    isLooping = true
                }
                play()
            }
        }
    }

    private fun stopRingtone() {
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    override fun onDestroy() {
        stopRingtone()
        super.onDestroy()
    }
}

@Composable
private fun IncomingCallUi(
    headline: String,
    subtitle: String,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E2A16))
            .padding(28.dp),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                headline,
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFA5D6A7),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            Box(
                modifier = Modifier
                    .size(116.dp)
                    .background(Color(0xFF1B5E20), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(56.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "Saathi (साथी)",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xFFDCE7DC),
                textAlign = TextAlign.Center,
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 48.dp, start = 24.dp, end = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                FloatingActionButton(
                    onClick = onDecline,
                    containerColor = Color(0xFFD32F2F),
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.size(76.dp),
                ) {
                    Icon(
                        Icons.Rounded.CallEnd,
                        contentDescription = "Decline",
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("Decline", color = Color.White, style = MaterialTheme.typography.bodyLarge)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                FloatingActionButton(
                    onClick = onAnswer,
                    containerColor = Color(0xFF2E7D32),
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.size(76.dp),
                ) {
                    Icon(
                        Icons.Rounded.Call,
                        contentDescription = "Answer",
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text("Answer", color = Color.White, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
