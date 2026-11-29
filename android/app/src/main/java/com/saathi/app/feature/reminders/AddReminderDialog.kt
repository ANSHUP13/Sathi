package com.saathi.app.feature.reminders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.saathi.app.core.network.HealthReminderDto
import com.saathi.app.core.network.LinkedElderDto
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddReminderDialog(
    isSaving: Boolean,
    isCaretaker: Boolean,
    linkedElders: List<LinkedElderDto> = emptyList(),
    initialElderId: String? = null,
    editingReminder: HealthReminderDto? = null,
    onDismiss: () -> Unit,
    onConfirm: (
        reminderType: String,
        title: String,
        description: String?,
        scheduledAtIso: String,
        frequency: String,
        targetElderId: String?,
    ) -> Unit,
) {
    val context = LocalContext.current
    val initialZdt = remember(editingReminder) {
        editingReminder?.scheduledAt?.let {
            runCatching {
                ZonedDateTime.parse(it).withZoneSameInstant(ZoneId.systemDefault())
            }.getOrNull()
        }
    }
    var targetElderId by remember(initialElderId, linkedElders) {
        mutableStateOf(initialElderId ?: linkedElders.firstOrNull()?.elderUserId)
    }
    var reminderType by remember(editingReminder) {
        mutableStateOf(editingReminder?.reminderType ?: "medication")
    }
    var alertStyle by remember(editingReminder) {
        mutableStateOf(
            if (editingReminder == null || editingReminder.frequency.endsWith(":call")) "call" else "alert",
        )
    }
    var title by remember(editingReminder) { mutableStateOf(editingReminder?.title.orEmpty()) }
    var description by remember(editingReminder) { mutableStateOf(editingReminder?.description.orEmpty()) }
    var frequency by remember(editingReminder) {
        mutableStateOf(editingReminder?.frequency?.substringBefore(":") ?: "daily")
    }
    var selectedDate by remember(editingReminder) {
        mutableStateOf(initialZdt?.toLocalDate() ?: LocalDate.now())
    }
    var selectedDayOfWeek by remember(editingReminder) {
        mutableStateOf(initialZdt?.dayOfWeek ?: LocalDate.now().dayOfWeek)
    }
    var selectedHour by remember(editingReminder) { mutableIntStateOf(initialZdt?.hour ?: 8) }
    var selectedMinute by remember(editingReminder) { mutableIntStateOf(initialZdt?.minute ?: 0) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val formattedTime = remember(selectedHour, selectedMinute) {
        LocalTime.of(selectedHour, selectedMinute)
            .format(DateTimeFormatter.ofPattern("hh:mm a", Locale.getDefault()))
    }
    val formattedDate = remember(selectedDate) {
        selectedDate.format(DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", Locale.getDefault()))
    }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = {
            Text(
                when {
                    editingReminder != null -> "Edit Reminder"
                    isCaretaker -> "Set Reminder for Elder"
                    else -> "Add New Reminder"
                },
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isCaretaker && linkedElders.isNotEmpty() && editingReminder == null) {
                    Text("For Elder", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        linkedElders.forEach { elder ->
                            FilterChip(
                                selected = targetElderId == elder.elderUserId,
                                onClick = { targetElderId = elder.elderUserId },
                                label = { Text("${elder.elderName} (${elder.relationship})") },
                            )
                        }
                    }
                }

                Text("Type", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "medication" to "Medicine",
                        "checkup" to "Checkup",
                        "follow_up" to "Follow-up",
                        "custom" to "Custom",
                    ).forEach { (typeKey, label) ->
                        FilterChip(
                            selected = reminderType == typeKey,
                            onClick = { reminderType = typeKey },
                            label = { Text(label) },
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        validationError = null
                    },
                    label = { Text("Reminder Message *") },
                    placeholder = {
                        Text(
                            if (isCaretaker) "e.g. 12am daily medicine lena he aapko"
                            else "e.g. Morning BP medicine",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                    maxLines = 2,
                )

                Text("Reminder Style", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = alertStyle == "call",
                        onClick = { alertStyle = "call" },
                        label = { Text("Voice Call (Check-In)", maxLines = 1) },
                    )
                    FilterChip(
                        selected = alertStyle == "alert",
                        onClick = { alertStyle = "alert" },
                        label = { Text("Notification Alert", maxLines = 1) },
                    )
                }

                Text("Repeat", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "daily" to "Daily",
                        "once" to "Once",
                        "weekly" to "Weekly",
                    ).forEach { (freqKey, label) ->
                        FilterChip(
                            selected = frequency == freqKey,
                            onClick = {
                                frequency = freqKey
                                validationError = null
                            },
                            label = { Text(label) },
                        )
                    }
                }

                if (frequency == "once") {
                    Text("Date *", style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(
                        onClick = {
                            DatePickerDialog(
                                context,
                                { _, year, month, dayOfMonth ->
                                    selectedDate = LocalDate.of(year, month + 1, dayOfMonth)
                                    validationError = null
                                },
                                selectedDate.year,
                                selectedDate.monthValue - 1,
                                selectedDate.dayOfMonth,
                            ).apply {
                                datePicker.minDate = System.currentTimeMillis() - 1000L
                            }.show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.CalendarToday, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Date: $formattedDate")
                    }
                } else if (frequency == "weekly") {
                    Text("Select Day *", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            DayOfWeek.MONDAY to "Mon",
                            DayOfWeek.TUESDAY to "Tue",
                            DayOfWeek.WEDNESDAY to "Wed",
                            DayOfWeek.THURSDAY to "Thu",
                            DayOfWeek.FRIDAY to "Fri",
                            DayOfWeek.SATURDAY to "Sat",
                            DayOfWeek.SUNDAY to "Sun",
                        ).forEach { (day, label) ->
                            FilterChip(
                                selected = selectedDayOfWeek == day,
                                onClick = { selectedDayOfWeek = day },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                Text("Time ($formattedTime)", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "8 AM" to (8 to 0),
                        "1 PM" to (13 to 0),
                        "9 PM" to (21 to 0),
                        "12 AM" to (0 to 0),
                    ).forEach { (label, hm) ->
                        FilterChip(
                            selected = selectedHour == hm.first && selectedMinute == hm.second,
                            onClick = {
                                selectedHour = hm.first
                                selectedMinute = hm.second
                                validationError = null
                            },
                            label = { Text(label) },
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        TimePickerDialog(
                            context,
                            { _, hourOfDay, minute ->
                                selectedHour = hourOfDay
                                selectedMinute = minute
                                validationError = null
                            },
                            selectedHour,
                            selectedMinute,
                            false,
                        ).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.AccessTime, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Pick Custom Time ($formattedTime)")
                }

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Note (Optional)") },
                    placeholder = { Text("e.g. Take after dinner with warm water") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2,
                )

                validationError?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedTitle = title.trim()
                    if (trimmedTitle.isBlank()) {
                        validationError = "Please enter a reminder message."
                        return@Button
                    }
                    val zone = ZoneId.systemDefault()
                    val now = ZonedDateTime.now(zone)
                    val chosenTime = LocalTime.of(selectedHour, selectedMinute)

                    val target = when (frequency) {
                        "once" -> {
                            val candidate = ZonedDateTime.of(selectedDate, chosenTime, zone)
                            if (!candidate.isAfter(now)) {
                                validationError = "Please select a future date and time."
                                return@Button
                            }
                            candidate
                        }
                        "weekly" -> {
                            val candidateDate = if (LocalDate.now(zone).dayOfWeek == selectedDayOfWeek &&
                                chosenTime.isAfter(now.toLocalTime())
                            ) {
                                LocalDate.now(zone)
                            } else {
                                LocalDate.now(zone).with(TemporalAdjusters.next(selectedDayOfWeek))
                            }
                            ZonedDateTime.of(candidateDate, chosenTime, zone)
                        }
                        else -> { // daily
                            var candidate = ZonedDateTime.of(LocalDate.now(zone), chosenTime, zone)
                            if (!candidate.isAfter(now)) {
                                candidate = candidate.plusDays(1)
                            }
                            candidate
                        }
                    }

                    val iso = target.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    val encodedFrequency = if (alertStyle == "call") "$frequency:call" else frequency
                    onConfirm(
                        reminderType,
                        trimmedTitle,
                        description.trim().ifBlank { null },
                        iso,
                        encodedFrequency,
                        targetElderId,
                    )
                },
                enabled = !isSaving,
            ) {
                Text(if (isSaving) "Saving..." else "Save Reminder")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        },
    )
}

internal fun formatReminderSchedule(scheduledAtIso: String): String {
    return runCatching {
        val zdt = ZonedDateTime.parse(scheduledAtIso)
            .withZoneSameInstant(ZoneId.systemDefault())
        zdt.format(DateTimeFormatter.ofPattern("hh:mm a, EEE dd MMM", Locale.getDefault()))
    }.getOrDefault(scheduledAtIso.take(16).replace("T", " "))
}
