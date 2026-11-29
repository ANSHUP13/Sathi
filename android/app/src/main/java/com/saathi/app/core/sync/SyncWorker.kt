package com.saathi.app.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.saathi.app.core.database.SyncMutationDao
import com.saathi.app.core.database.WellnessCheckinDao
import com.saathi.app.core.network.RoutineCompleteRequest
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.WellnessCheckinInput
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncMutationDao: SyncMutationDao,
    private val wellnessCheckinDao: WellnessCheckinDao,
    private val apiService: SaathiApiService,
    private val json: Json,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val pending = syncMutationDao.getPendingFifo()
        for (mutation in pending) {
            try {
                when (mutation.mutationType) {
                    "WELLNESS_CHECKIN" -> {
                        val req = json.decodeFromString<WellnessCheckinInput>(mutation.payloadJson)
                        apiService.submitCheckin(mutation.elderId, mutation.clientMutationId, req)
                        wellnessCheckinDao.markSynced(mutation.clientMutationId)
                    }
                    "ROUTINE_COMPLETE" -> {
                        val routineId = mutation.targetId ?: continue
                        val req = json.decodeFromString<RoutineCompleteRequest>(mutation.payloadJson)
                        apiService.completeRoutine(
                            mutation.elderId,
                            routineId,
                            mutation.clientMutationId,
                            req,
                        )
                    }
                    "REMINDER_COMPLETE" -> {
                        val reminderId = mutation.targetId ?: continue
                        apiService.completeHealthReminder(
                            mutation.elderId,
                            reminderId,
                            mutation.clientMutationId,
                        )
                    }
                }
                syncMutationDao.deleteById(mutation.clientMutationId)
            } catch (_: Exception) {
                syncMutationDao.incrementAttempts(mutation.clientMutationId)
                return Result.retry()
            }
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_SYNC_WORK = "saathi_offline_sync"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_SYNC_WORK,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }
    }
}
