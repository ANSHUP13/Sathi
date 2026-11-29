package com.saathi.app.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ReminderDao {
    @Query("SELECT * FROM cached_reminders WHERE elderId = :elderId ORDER BY scheduledAt ASC")
    fun observeForElder(elderId: String): Flow<List<CachedReminderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedReminderEntity>)

    @Query("UPDATE cached_reminders SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("DELETE FROM cached_reminders WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface CareContactDao {
    @Query("SELECT * FROM cached_care_contacts WHERE elderId = :elderId ORDER BY isPrimary DESC, priority ASC")
    fun observeForElder(elderId: String): Flow<List<CachedCareContactEntity>>

    @Query("SELECT * FROM cached_care_contacts WHERE elderId = :elderId ORDER BY isPrimary DESC, priority ASC LIMIT 1")
    suspend fun getPrimaryContact(elderId: String): CachedCareContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedCareContactEntity>)

    @Query("DELETE FROM cached_care_contacts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_care_contacts WHERE elderId = :elderId")
    suspend fun deleteForElder(elderId: String)

    @Transaction
    suspend fun replaceForElder(elderId: String, items: List<CachedCareContactEntity>) {
        deleteForElder(elderId)
        if (items.isNotEmpty()) {
            upsertAll(items)
        }
    }
}

@Dao
interface WellnessCheckinDao {
    @Query("SELECT * FROM local_wellness_checkins WHERE elderId = :elderId AND checkinDate = :date LIMIT 1")
    fun observeByDate(elderId: String, date: String): Flow<LocalWellnessCheckinEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LocalWellnessCheckinEntity)

    @Query("UPDATE local_wellness_checkins SET syncStatus = 'SYNCED' WHERE clientMutationId = :mutationId")
    suspend fun markSynced(mutationId: String)
}

@Dao
interface SyncMutationDao {
    @Query("SELECT * FROM sync_mutations ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingFifo(): List<SyncMutationEntity>

    @Query("SELECT COUNT(*) FROM sync_mutations")
    fun observePendingCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(mutation: SyncMutationEntity)

    @Query("DELETE FROM sync_mutations WHERE clientMutationId = :mutationId")
    suspend fun deleteById(mutationId: String)

    @Query("UPDATE sync_mutations SET attemptCount = attemptCount + 1 WHERE clientMutationId = :mutationId")
    suspend fun incrementAttempts(mutationId: String)
}
