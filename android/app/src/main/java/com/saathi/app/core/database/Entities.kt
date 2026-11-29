package com.saathi.app.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cached_reminders")
data class CachedReminderEntity(
    @PrimaryKey val id: String,
    val elderId: String,
    val title: String,
    val reminderType: String,
    val scheduledAt: String,
    val status: String,
)

@Entity(tableName = "cached_care_contacts")
data class CachedCareContactEntity(
    @PrimaryKey val id: String,
    val elderId: String,
    val name: String,
    val relationship: String,
    val phoneE164: String,
    val priority: Int,
    val isPrimary: Boolean,
)

@Entity(tableName = "local_wellness_checkins")
data class LocalWellnessCheckinEntity(
    @PrimaryKey val checkinDate: String,
    val elderId: String,
    val mood: Int?,
    val energy: Int?,
    val note: String?,
    val syncStatus: String,
    val clientMutationId: String,
)

@Entity(tableName = "sync_mutations")
data class SyncMutationEntity(
    @PrimaryKey val clientMutationId: String,
    val elderId: String,
    val mutationType: String, // WELLNESS_CHECKIN | ROUTINE_COMPLETE | REMINDER_COMPLETE
    val targetId: String?,
    val payloadJson: String,
    val createdAtEpochMs: Long,
    val attemptCount: Int = 0,
)
