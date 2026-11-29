package com.saathi.app.core.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.saathi.app.MainActivity
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.feature.companion.CheckinCallScheduler
import com.saathi.app.feature.emergency.SosAlertEscalationScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

@AndroidEntryPoint
class SaathiBackgroundMonitorService : Service() {

    @Inject lateinit var sessionStore: SessionStore
    @Inject lateinit var apiService: SaathiApiService

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
        serviceScope.launch {
            while (true) {
                val session = sessionStore.sessionFlow.first()
                if (session.accessToken.isNullOrBlank()) {
                    stopSelf()
                    break
                }
                if (session.accountType == "caretaker") {
                    checkCaretakerSosAlerts()
                } else if (session.accountType == "elder") {
                    checkElderCheckinCalls()
                }
                delay(15_000L)
            }
        }
    }

    private suspend fun checkCaretakerSosAlerts() {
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
                    context = applicationContext,
                    eventId = eventId,
                    notifId = activeSos.id,
                    elderId = elderId,
                    elderName = elderName,
                    elderPhone = elderPhone,
                    body = activeSos.body,
                )
            } else {
                SosAlertEscalationScheduler.clearAndCancel(applicationContext)
            }
        }
    }

    private suspend fun checkElderCheckinCalls() {
        runCatching {
            val notifications = apiService.listNotifications(limit = 10).items
            val pendingCheckin = notifications.firstOrNull {
                it.notificationType == "ai_checkin_call" && it.acknowledgedAt == null
            } ?: return@runCatching
            runCatching { apiService.acknowledgeNotification(pendingCheckin.id) }
            CheckinCallScheduler.showIncomingCheckinCall(applicationContext)
        }
    }

    private fun startForegroundCompat() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mgr != null) {
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Saathi Care Monitor",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Keeps Saathi ready for incoming check-in calls and SOS alerts"
                    }
                )
            }
        }
        val openPending = PendingIntent.getActivity(
            this,
            9001,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("Saathi is active")
            .setContentText("Ready for check-in calls & SOS alerts")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(openPending)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "saathi_monitor_channel"
        private const val NOTIF_ID = 90001

        fun start(context: Context) {
            val intent = Intent(context, SaathiBackgroundMonitorService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, SaathiBackgroundMonitorService::class.java))
            }
        }
    }
}
