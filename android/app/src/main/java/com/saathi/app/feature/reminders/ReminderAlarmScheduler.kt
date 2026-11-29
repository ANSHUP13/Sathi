package com.saathi.app.feature.reminders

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
import com.saathi.app.MainActivity
import com.saathi.app.core.datastore.SessionStore
import com.saathi.app.core.network.HealthReminderDto
import com.saathi.app.core.network.MissedReminderReportRequest
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.feature.companion.CheckinCallScheduler
import com.saathi.app.feature.companion.IncomingSaathiCallActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import kotlin.math.abs

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReminderReceiverEntryPoint {
    fun apiService(): SaathiApiService
    fun sessionStore(): SessionStore
}

private const val REMINDER_CHANNEL_ID = "saathi_health_reminders"
private const val REMINDER_CALL_CHANNEL_ID = "saathi_reminder_calls"
private const val PREFS_REMINDERS = "saathi_reminder_prefs"
private const val KEY_ACK_IDS = "acknowledged_reminder_ids"
private const val KEY_RETRY_COUNT = "followup_retry_count"
private const val KEY_RETRY_INTERVAL_MIN = "followup_retry_interval_minutes"

private const val ACTION_FIRE_REMINDER = "com.saathi.app.ACTION_FIRE_REMINDER"
private const val ACTION_ACK_REMINDER = "com.saathi.app.ACTION_ACK_REMINDER"

private const val EXTRA_REMINDER_ID = "reminder_id"
private const val EXTRA_REMINDER_TITLE = "reminder_title"
private const val EXTRA_REMINDER_TYPE = "reminder_type"
private const val EXTRA_REMINDER_FREQUENCY = "reminder_frequency"
private const val EXTRA_RETRY_COUNT = "retry_count"

private const val DEFAULT_RETRY_INTERVAL_MIN = 10 // Retry every 10 minutes by default
private const val DEFAULT_MAX_RETRIES = 6 // Up to 6 retries by default (caretaker alerted at attempt 4)

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        if (intent.action == ACTION_ACK_REMINDER) {
            ReminderAlarmScheduler.acknowledgeAndCancel(context, id)
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val entryPoint = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        ReminderReceiverEntryPoint::class.java,
                    )
                    val elderId = entryPoint.sessionStore().sessionFlow.first().activeElderId
                    if (!elderId.isNullOrBlank()) {
                        entryPoint.apiService().completeHealthReminder(
                            elderId = elderId,
                            reminderId = id,
                            idempotencyKey = "done_$id",
                        )
                    }
                }
                pendingResult.finish()
            }
            return
        }

        val title = intent.getStringExtra(EXTRA_REMINDER_TITLE) ?: "Health Reminder"
        val type = intent.getStringExtra(EXTRA_REMINDER_TYPE) ?: "Reminder"
        val frequency = intent.getStringExtra(EXTRA_REMINDER_FREQUENCY) ?: "once"
        val retryCount = intent.getIntExtra(EXTRA_RETRY_COUNT, 0)
        val isCallStyle = frequency.endsWith(":call")
        val baseFreq = frequency.substringBefore(":")

        // On the initial trigger (retryCount == 0), clear any old ack for a recurring reminder
        // and schedule the next daily / weekly occurrence.
        if (retryCount == 0) {
            ReminderAlarmScheduler.clearAcknowledged(context, id)
            if (baseFreq == "daily") {
                ReminderAlarmScheduler.scheduleAtMillis(
                    context = context,
                    id = id,
                    title = title,
                    type = type,
                    frequency = frequency,
                    triggerMs = System.currentTimeMillis() + 24L * 60L * 60L * 1000L,
                )
            } else if (baseFreq == "weekly") {
                ReminderAlarmScheduler.scheduleAtMillis(
                    context = context,
                    id = id,
                    title = title,
                    type = type,
                    frequency = frequency,
                    triggerMs = System.currentTimeMillis() + 7L * 24L * 60L * 60L * 1000L,
                )
            }
        } else if (ReminderAlarmScheduler.isAcknowledged(context, id)) {
            return
        }

        // After 3 unacknowledged attempts (on the 4th attempt), inform the caretaker
        if (retryCount == 3) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val entryPoint = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        ReminderReceiverEntryPoint::class.java,
                    )
                    val elderId = entryPoint.sessionStore().sessionFlow.first().activeElderId
                    if (!elderId.isNullOrBlank()) {
                        entryPoint.apiService().reportMissedReminder(
                            elderId = elderId,
                            reminderId = id,
                            request = MissedReminderReportRequest(attempts = retryCount + 1),
                        )
                    }
                }
                pendingResult.finish()
            }
        }

        // Schedule next retry until acknowledged or marked done
        val maxRetries = ReminderAlarmScheduler.getMaxRetries(context)
        if (retryCount < maxRetries) {
            ReminderAlarmScheduler.scheduleRetry(
                context = context,
                id = id,
                title = title,
                type = type,
                frequency = frequency,
                nextRetryCount = retryCount + 1,
            )
        }

        val displayTitle = if (retryCount > 0) "$title (Reminder #${retryCount + 1})" else title
        if (isCallStyle) {
            triggerCallStyleReminder(context, id, displayTitle, title, type)
        } else {
            triggerAlertStyleReminder(context, id, displayTitle, type)
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // permission checked via hasNotifyPerm() before notify()
    private fun triggerCallStyleReminder(
        context: Context,
        id: String,
        displayTitle: String,
        rawTitle: String,
        type: String,
    ) {
        ensureChannel(context, REMINDER_CALL_CHANNEL_ID, "Saathi Reminder Calls")
        val fullScreenIntent = Intent(context, IncomingSaathiCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(IncomingSaathiCallActivity.EXTRA_CALL_HEADLINE, "Saathi $type Reminder Call")
            putExtra(IncomingSaathiCallActivity.EXTRA_CALL_SUBTITLE, displayTitle)
            putExtra(IncomingSaathiCallActivity.EXTRA_REMINDER_TITLE, rawTitle)
            putExtra(IncomingSaathiCallActivity.EXTRA_REMINDER_ID, id)
        }
        val fullScreenPending = PendingIntent.getActivity(
            context,
            abs(id.hashCode()) + 100,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        if (hasNotifyPerm(context)) {
            val notifMgr = NotificationManagerCompat.from(context)
            notifMgr.cancel(abs(id.hashCode()))
            val ackPending = buildAckPendingIntent(context, id)
            val notification = NotificationCompat.Builder(context, REMINDER_CALL_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("Saathi Reminder Call")
                .setContentText(displayTitle)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOnlyAlertOnce(false)
                .setDefaults(NotificationCompat.DEFAULT_LIGHTS or NotificationCompat.DEFAULT_VIBRATE)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setAutoCancel(true)
                .addAction(0, "Mark as Done", ackPending)
                .setFullScreenIntent(fullScreenPending, true)
                .setContentIntent(fullScreenPending)
                .build()
            notifMgr.notify(abs(id.hashCode()), notification)
        }

        runCatching { context.startActivity(fullScreenIntent) }
    }

    @android.annotation.SuppressLint("MissingPermission") // permission checked via hasNotifyPerm() guard before notify()
    private fun triggerAlertStyleReminder(context: Context, id: String, title: String, type: String) {
        ensureChannel(context, REMINDER_CHANNEL_ID, "Health & Medicine Reminders")
        if (!hasNotifyPerm(context)) return

        val notifMgr = NotificationManagerCompat.from(context)
        notifMgr.cancel(abs(id.hashCode()))

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            abs(id.hashCode()),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val ackPending = buildAckPendingIntent(context, id)

        val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Saathi $type Reminder")
            .setContentText(title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(false)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setAutoCancel(true)
            .addAction(0, "Mark as Done", ackPending)
            .setContentIntent(contentIntent)
            .build()

        notifMgr.notify(abs(id.hashCode()), notification)
    }

    private fun buildAckPendingIntent(context: Context, id: String): PendingIntent {
        val ackIntent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ACTION_ACK_REMINDER
            putExtra(EXTRA_REMINDER_ID, id)
        }
        return PendingIntent.getBroadcast(
            context,
            abs("${id}_ack".hashCode()),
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

    private fun ensureChannel(context: Context, channelId: String, name: String) {
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(channelId) != null) return
        val channel = NotificationChannel(
            channelId,
            name,
            NotificationManager.IMPORTANCE_HIGH,
        )
        mgr.createNotificationChannel(channel)
    }
}

object ReminderAlarmScheduler {
    fun getMaxRetries(context: Context): Int {
        return context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
            .getInt(KEY_RETRY_COUNT, DEFAULT_MAX_RETRIES)
            .coerceIn(0, 10)
    }

    fun setMaxRetries(context: Context, count: Int) {
        context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RETRY_COUNT, count.coerceIn(0, 10))
            .apply()
    }

    fun getRetryIntervalMinutes(context: Context): Int {
        return context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
            .getInt(KEY_RETRY_INTERVAL_MIN, DEFAULT_RETRY_INTERVAL_MIN)
            .coerceIn(1, 60)
    }

    fun setRetryIntervalMinutes(context: Context, minutes: Int) {
        context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_RETRY_INTERVAL_MIN, minutes.coerceIn(1, 60))
            .apply()
    }

    fun scheduleFromDtos(context: Context, reminders: List<HealthReminderDto>) {
        // Prune stale acknowledged IDs so SharedPreferences never grows unbounded
        val activeIds = reminders.map { it.id }.toSet()
        val prefs = context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
        val existingAck = prefs.getStringSet(KEY_ACK_IDS, emptySet()) ?: emptySet()
        val prunedAck = existingAck.intersect(activeIds)
        if (prunedAck.size != existingAck.size) {
            prefs.edit().putStringSet(KEY_ACK_IDS, prunedAck).apply()
        }

        val nowMs = System.currentTimeMillis()
        reminders.forEach { rem ->
            if (rem.status == "completed" || rem.status == "cancelled") {
                acknowledgeAndCancel(context, rem.id)
                return@forEach
            }
            // Active reminders that are not completed yet should not stay silenced
            clearAcknowledged(context, rem.id)
            val triggerMs = runCatching {
                ZonedDateTime.parse(rem.scheduledAt).toInstant().toEpochMilli()
            }.getOrNull() ?: return@forEach

            val effectiveTriggerMs = when {
                triggerMs > nowMs -> {
                    // Future or edited reminder time: ensure it is not blocked by an older acknowledgment
                    clearAcknowledged(context, rem.id)
                    triggerMs
                }
                // Catch up if reminder fired/missed within last 60 minutes and not acknowledged/retrying yet
                nowMs - triggerMs <= 60L * 60L * 1000L && !isAcknowledged(context, rem.id) -> {
                    val retryPending = PendingIntent.getBroadcast(
                        context,
                        abs("${rem.id}_retry".hashCode()),
                        Intent(context, ReminderAlarmReceiver::class.java).setAction(ACTION_FIRE_REMINDER),
                        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
                    )
                    if (retryPending != null) return@forEach
                    nowMs + 5_000L
                }
                else -> return@forEach
            }

            scheduleAtMillis(
                context = context,
                id = rem.id,
                title = rem.title,
                type = rem.reminderType.replaceFirstChar { it.uppercase() },
                frequency = rem.frequency,
                triggerMs = effectiveTriggerMs,
            )
        }
    }

    fun isAcknowledged(context: Context, id: String): Boolean {
        val set = context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
            .getStringSet(KEY_ACK_IDS, emptySet()) ?: emptySet()
        return id in set
    }

    fun clearAcknowledged(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
        val updated = (prefs.getStringSet(KEY_ACK_IDS, emptySet()) ?: emptySet()).toMutableSet()
        if (updated.remove(id)) {
            prefs.edit().putStringSet(KEY_ACK_IDS, updated).apply()
        }
    }

    fun acknowledgeAndCancel(context: Context, id: String) {
        val prefs = context.getSharedPreferences(PREFS_REMINDERS, Context.MODE_PRIVATE)
        val updated = (prefs.getStringSet(KEY_ACK_IDS, emptySet()) ?: emptySet()).toMutableSet()
        updated.add(id)
        prefs.edit().putStringSet(KEY_ACK_IDS, updated).apply()

        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val retryIntent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ACTION_FIRE_REMINDER
        }
        val retryPending = PendingIntent.getBroadcast(
            context,
            abs("${id}_retry".hashCode()),
            retryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager?.cancel(retryPending)
        NotificationManagerCompat.from(context).cancel(abs(id.hashCode()))
    }

    fun scheduleRetry(
        context: Context,
        id: String,
        title: String,
        type: String,
        frequency: String,
        nextRetryCount: Int,
    ) {
        val intervalMs = getRetryIntervalMinutes(context) * 60L * 1000L
        scheduleExact(
            context = context,
            requestCode = abs("${id}_retry".hashCode()),
            id = id,
            title = title,
            type = type,
            frequency = frequency,
            retryCount = nextRetryCount,
            triggerMs = System.currentTimeMillis() + intervalMs,
        )
    }

    fun scheduleAtMillis(
        context: Context,
        id: String,
        title: String,
        type: String,
        frequency: String,
        triggerMs: Long,
    ) {
        scheduleExact(
            context = context,
            requestCode = abs(id.hashCode()),
            id = id,
            title = title,
            type = type,
            frequency = frequency,
            retryCount = 0,
            triggerMs = triggerMs,
        )
    }

    private fun scheduleExact(
        context: Context,
        requestCode: Int,
        id: String,
        title: String,
        type: String,
        frequency: String,
        retryCount: Int,
        triggerMs: Long,
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ACTION_FIRE_REMINDER
            putExtra(EXTRA_REMINDER_ID, id)
            putExtra(EXTRA_REMINDER_TITLE, title)
            putExtra(EXTRA_REMINDER_TYPE, type)
            putExtra(EXTRA_REMINDER_FREQUENCY, frequency)
            putExtra(EXTRA_RETRY_COUNT, retryCount)
        }
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            val showIntent = PendingIntent.getActivity(
                context,
                requestCode + 200,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerMs, showIntent),
                pending,
            )
        }.onFailure {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pending)
                } else {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pending)
                }
            }
        }
    }
}

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    ReminderReceiverEntryPoint::class.java,
                )
                val session = entryPoint.sessionStore().sessionFlow.first()
                val elderId = session.activeElderId
                if (session.accountType == "elder" && !elderId.isNullOrBlank()) {
                    CheckinCallScheduler.scheduleNext(context)
                    val reminders = entryPoint.apiService().listHealthReminders(elderId).items
                    ReminderAlarmScheduler.scheduleFromDtos(context, reminders)
                }
            }
            pending.finish()
        }
    }
}
