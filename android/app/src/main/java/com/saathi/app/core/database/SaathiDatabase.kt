package com.saathi.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        CachedReminderEntity::class,
        CachedCareContactEntity::class,
        LocalWellnessCheckinEntity::class,
        SyncMutationEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class SaathiDatabase : RoomDatabase() {
    abstract fun reminderDao(): ReminderDao
    abstract fun careContactDao(): CareContactDao
    abstract fun wellnessCheckinDao(): WellnessCheckinDao
    abstract fun syncMutationDao(): SyncMutationDao
}
