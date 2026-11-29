package com.saathi.app.feature.companion

import android.Manifest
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
import java.time.LocalTime

private const val CHECKIN_CHANNEL_ID = "saathi_proactive_checkin_call"
private const val CHECKIN_ALARM_REQUEST_CODE = 3003
private const val DEFAULT_CHECKIN_HOURS = 3 // Every 3 hours by default
private const val DEFAULT_QUIET_START_HOUR = 22 // 10 PM
private const val DEFAULT_QUIET_END_HOUR = 7 // 7 AM
private const val PREFS_CHECKIN = "saathi_checkin_prefs"
private const val KEY_CHECKIN_ENABLED = "checkin_call_enabled"
private const val KEY_CHECKIN_HOURS = "checkin_interval_hours"
private const val KEY_QUIET_HOURS = "quiet_hours_enabled"
private const val KEY_QUIET_START_HOUR = "quiet_start_hour"
private const val KEY_QUIET_END_HOUR = "quiet_end_hour"

class CheckinCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!CheckinCallScheduler.isCheckinEnabled(context)) {
            return
        }
        // Schedule the next check-in automatically
        CheckinCallScheduler.scheduleNext(context)
        if (CheckinCallScheduler.isCurrentlyQuietHours(context)) {
            return
        }
        CheckinCallScheduler.showIncomingCheckinCall(context)
    }
}

object CheckinCallScheduler {
    fun isCheckinEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .getBoolean(KEY_CHECKIN_ENABLED, true)
    }

    fun setCheckinEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CHECKIN_ENABLED, enabled)
            .apply()
        if (enabled) {
            scheduleNext(context)
        } else {
            cancelScheduled(context)
        }
    }

    fun getIntervalHours(context: Context): Int {
        return context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .getInt(KEY_CHECKIN_HOURS, DEFAULT_CHECKIN_HOURS)
            .coerceIn(1, 12)
    }

    fun setIntervalHours(context: Context, hours: Int) {
        context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CHECKIN_HOURS, hours.coerceIn(1, 12))
            .apply()
        if (isCheckinEnabled(context)) {
            scheduleNext(context)
        }
    }

    fun isQuietHoursEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .getBoolean(KEY_QUIET_HOURS, true)
    }

    fun setQuietHoursEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_QUIET_HOURS, enabled)
            .apply()
    }

    fun getQuietStartHour(context: Context): Int {
        return context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .getInt(KEY_QUIET_START_HOUR, DEFAULT_QUIET_START_HOUR)
            .coerceIn(18, 23)
    }

    fun setQuietStartHour(context: Context, hour: Int) {
        context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_QUIET_START_HOUR, hour.coerceIn(18, 23))
            .apply()
    }

    fun getQuietEndHour(context: Context): Int {
        return context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .getInt(KEY_QUIET_END_HOUR, DEFAULT_QUIET_END_HOUR)
            .coerceIn(5, 11)
    }

    fun setQuietEndHour(context: Context, hour: Int) {
        context.getSharedPreferences(PREFS_CHECKIN, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_QUIET_END_HOUR, hour.coerceIn(5, 11))
            .apply()
    }

    fun isCurrentlyQuietHours(context: Context): Boolean {
        if (!isQuietHoursEnabled(context)) return false
        val hour = LocalTime.now().hour
        val start = getQuietStartHour(context)
        val end = getQuietEndHour(context)
        return if (start > end) hour >= start || hour < end else hour in start until end
    }

    fun cancelScheduled(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, CheckinCallReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            CHECKIN_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager.cancel(pending)
    }

    fun scheduleNext(context: Context) {
        if (!isCheckinEnabled(context)) {
            cancelScheduled(context)
            return
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intervalMs = getIntervalHours(context) * 60L * 60L * 1000L
        val triggerAt = System.currentTimeMillis() + intervalMs
        val intent = Intent(context, CheckinCallReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            CHECKIN_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val showIntent = PendingIntent.getActivity(
            context,
            CHECKIN_ALARM_REQUEST_CODE + 2,
            Intent(context, com.saathi.app.MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAt, showIntent),
                pending,
            )
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // permission checked via hasNotifyPerm guard before notify()
    fun showIncomingCheckinCall(context: Context) {
        ensureChannel(context)

        val fullScreenIntent = Intent(context, IncomingSaathiCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val fullScreenPending = PendingIntent.getActivity(
            context,
            CHECKIN_ALARM_REQUEST_CODE + 1,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val hasNotifyPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

        if (hasNotifyPerm) {
            val notification = NotificationCompat.Builder(context, CHECKIN_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("Saathi is calling you")
                .setContentText("Wellness Check-In • Tap to answer")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setAutoCancel(true)
                .setFullScreenIntent(fullScreenPending, true)
                .setContentIntent(fullScreenPending)
                .build()

            NotificationManagerCompat.from(context).notify(CHECKIN_ALARM_REQUEST_CODE, notification)
        }

        // Also launch directly if allowed (e.g. when app is open or user triggers test call)
        runCatching { context.startActivity(fullScreenIntent) }
    }

    private fun ensureChannel(context: Context) {
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHECKIN_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHECKIN_CHANNEL_ID,
            "Saathi 3-Hour Check-In Calls",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Incoming wellness check-in calls from Saathi every 3 hours"
        }
        mgr.createNotificationChannel(channel)
    }
}
