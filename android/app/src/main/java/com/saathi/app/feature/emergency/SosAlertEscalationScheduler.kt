package com.saathi.app.feature.emergency

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.saathi.app.MainActivity
import com.saathi.app.feature.companion.IncomingSaathiCallActivity

object SosAlertEscalationScheduler {
    private const val PREFS_SOS = "saathi_sos_escalation_prefs"
    private const val KEY_EVENT_ID = "active_event_id"
    private const val KEY_NOTIF_ID = "active_notif_id"
    private const val KEY_ELDER_ID = "active_elder_id"
    private const val KEY_ELDER_NAME = "active_elder_name"
    private const val KEY_ELDER_PHONE = "active_elder_phone"
    private const val KEY_BODY = "active_body"
    private const val KEY_ATTEMPT = "attempt_count"
    private const val KEY_NEXT_STEP_AT = "next_step_at_ms"
    private const val KEY_CALL_LAUNCHED = "call_launched"

    private const val CHANNEL_SOS_ALERT = "saathi_sos_alert_channel"
    private const val CHANNEL_SOS_CALL = "saathi_sos_call_channel"
    private const val SOS_NOTIF_ID = 91101
    private const val SOS_CALL_NOTIF_ID = 91102
    private const val ALARM_REQUEST_CODE = 91103
    private const val RETRY_DELAY_MS = 120_000L // 2 minutes between retries
    private const val MAX_RETRIES = 3

    fun onActiveSosDetected(
        context: Context,
        eventId: String,
        notifId: String,
        elderId: String,
        elderName: String,
        elderPhone: String?,
        body: String,
    ) {
        val prefs = context.getSharedPreferences(PREFS_SOS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_EVENT_ID, null) == eventId) {
            // Already tracking this SOS event; check if the 2-minute timer has elapsed
            checkElapsedAndEscalateIfDue(context)
            return
        }
        val nextStepAt = System.currentTimeMillis() + RETRY_DELAY_MS
        prefs.edit()
            .putString(KEY_EVENT_ID, eventId)
            .putString(KEY_NOTIF_ID, notifId)
            .putString(KEY_ELDER_ID, elderId)
            .putString(KEY_ELDER_NAME, elderName)
            .putString(KEY_ELDER_PHONE, elderPhone ?: "")
            .putString(KEY_BODY, body)
            .putInt(KEY_ATTEMPT, 1)
            .putLong(KEY_NEXT_STEP_AT, nextStepAt)
            .putBoolean(KEY_CALL_LAUNCHED, false)
            .apply()

        postSosAlertNotification(
            context = context,
            attempt = 1,
            elderName = elderName,
            body = body,
            eventId = eventId,
            elderId = elderId,
            notifId = notifId,
        )
        scheduleNextStep(context, nextStepAt)
    }

    fun checkElapsedAndEscalateIfDue(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_SOS, Context.MODE_PRIVATE)
        prefs.getString(KEY_EVENT_ID, null) ?: return
        if (prefs.getBoolean(KEY_CALL_LAUNCHED, false)) return
        val nextStepAt = prefs.getLong(KEY_NEXT_STEP_AT, Long.MAX_VALUE)
        if (System.currentTimeMillis() >= nextStepAt) {
            handleEscalationTick(context)
        }
    }

    fun handleEscalationTick(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_SOS, Context.MODE_PRIVATE)
        val eventId = prefs.getString(KEY_EVENT_ID, null) ?: return
        if (prefs.getBoolean(KEY_CALL_LAUNCHED, false)) return
        val notifId = prefs.getString(KEY_NOTIF_ID, null) ?: return
        val elderId = prefs.getString(KEY_ELDER_ID, null) ?: return
        val elderName = prefs.getString(KEY_ELDER_NAME, null) ?: "Saathi Elder"
        val elderPhone = prefs.getString(KEY_ELDER_PHONE, null)
        val body = prefs.getString(KEY_BODY, null) ?: "$elderName needs urgent help!"
        val currentAttempt = prefs.getInt(KEY_ATTEMPT, 1)

        if (currentAttempt < MAX_RETRIES) {
            val nextAttempt = currentAttempt + 1
            val nextStepAt = System.currentTimeMillis() + RETRY_DELAY_MS
            prefs.edit()
                .putInt(KEY_ATTEMPT, nextAttempt)
                .putLong(KEY_NEXT_STEP_AT, nextStepAt)
                .apply()
            postSosAlertNotification(
                context = context,
                attempt = nextAttempt,
                elderName = elderName,
                body = body,
                eventId = eventId,
                elderId = elderId,
                notifId = notifId,
            )
            scheduleNextStep(context, nextStepAt)
        } else {
            // All 3 alert retries unacknowledged -> escalate to in-app Saathi SOS Call
            prefs.edit().putBoolean(KEY_CALL_LAUNCHED, true).apply()
            launchSosInAppCall(
                context = context,
                eventId = eventId,
                notifId = notifId,
                elderId = elderId,
                elderName = elderName,
                elderPhone = elderPhone,
            )
        }
    }

    fun clearAndCancel(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_SOS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_EVENT_ID)) {
            prefs.edit().clear().apply()
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, SosEscalationReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager.cancel(pending)
        val mgr = NotificationManagerCompat.from(context)
        mgr.cancel(SOS_NOTIF_ID)
        mgr.cancel(SOS_CALL_NOTIF_ID)
    }

    private fun scheduleNextStep(context: Context, triggerAtMs: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, SosEscalationReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val showIntent = PendingIntent.getActivity(
            context,
            ALARM_REQUEST_CODE + 1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // setAlarmClock is reliable even in Doze without requiring SCHEDULE_EXACT_ALARM grant
        runCatching {
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAtMs, showIntent),
                pending,
            )
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
            }
        }
    }

    private fun buildAckPendingIntent(
        context: Context,
        eventId: String,
        elderId: String,
        notifId: String,
    ): PendingIntent {
        val ackIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_ACK_SOS_EVENT_ID, eventId)
            putExtra(MainActivity.EXTRA_ACK_SOS_ELDER_ID, elderId)
            putExtra(MainActivity.EXTRA_ACK_SOS_NOTIF_ID, notifId)
        }
        return PendingIntent.getActivity(
            context,
            ALARM_REQUEST_CODE + 10,
            ackIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun hasNotifyPerm(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannel(context: Context, channelId: String, name: String, isCall: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel(channelId) == null) {
                val channel = NotificationChannel(
                    channelId,
                    name,
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    enableVibration(true)
                    setSound(
                        RingtoneManager.getDefaultUri(
                            if (isCall) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION
                        ),
                        null,
                    )
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun postSosAlertNotification(
        context: Context,
        attempt: Int,
        elderName: String,
        body: String,
        eventId: String,
        elderId: String,
        notifId: String,
    ) {
        ensureChannel(context, CHANNEL_SOS_ALERT, "Saathi SOS Alerts", isCall = false)
        if (!hasNotifyPerm(context)) return

        val mgr = NotificationManagerCompat.from(context)
        // Cancel previous attempt so sound, vibration, and heads-up alert fire freshly on each retry
        mgr.cancel(SOS_NOTIF_ID)

        val ackPending = buildAckPendingIntent(context, eventId, elderId, notifId)
        val notification = NotificationCompat.Builder(context, CHANNEL_SOS_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("🚨 SOS Alert ($attempt/$MAX_RETRIES): $elderName")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOnlyAlertOnce(false)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(ackPending)
            .addAction(0, "Acknowledge SOS", ackPending)
            .build()

        mgr.notify(SOS_NOTIF_ID, notification)
    }

    @SuppressLint("MissingPermission")
    private fun launchSosInAppCall(
        context: Context,
        eventId: String,
        notifId: String,
        elderId: String,
        elderName: String,
        elderPhone: String?,
    ) {
        ensureChannel(context, CHANNEL_SOS_CALL, "Saathi SOS Emergency Calls", isCall = true)
        val callIntent = Intent(context, IncomingSaathiCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(IncomingSaathiCallActivity.EXTRA_CALL_HEADLINE, "🚨 SOS Emergency Call")
            putExtra(
                IncomingSaathiCallActivity.EXTRA_CALL_SUBTITLE,
                "$elderName needs urgent help!\nTap Answer to Acknowledge",
            )
            putExtra(IncomingSaathiCallActivity.EXTRA_SOS_EVENT_ID, eventId)
            putExtra(IncomingSaathiCallActivity.EXTRA_SOS_ELDER_ID, elderId)
            putExtra(IncomingSaathiCallActivity.EXTRA_SOS_NOTIF_ID, notifId)
            putExtra(IncomingSaathiCallActivity.EXTRA_SOS_ELDER_NAME, elderName)
            putExtra(IncomingSaathiCallActivity.EXTRA_SOS_ELDER_PHONE, elderPhone ?: "")
        }

        if (hasNotifyPerm(context)) {
            val fullScreenPending = PendingIntent.getActivity(
                context,
                ALARM_REQUEST_CODE + 20,
                callIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val ackPending = buildAckPendingIntent(context, eventId, elderId, notifId)
            val notification = NotificationCompat.Builder(context, CHANNEL_SOS_CALL)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("🚨 Saathi SOS Call: $elderName")
                .setContentText("Tap to answer and acknowledge SOS emergency")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOnlyAlertOnce(false)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setAutoCancel(true)
                .addAction(0, "Acknowledge", ackPending)
                .setFullScreenIntent(fullScreenPending, true)
                .setContentIntent(fullScreenPending)
                .build()
            NotificationManagerCompat.from(context).notify(SOS_CALL_NOTIF_ID, notification)
        }

        runCatching { context.startActivity(callIntent) }
    }
}

class SosEscalationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SosAlertEscalationScheduler.handleEscalationTick(context)
    }
}
