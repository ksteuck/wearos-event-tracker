package com.example.eventtracker.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.eventtracker.data.EventRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repository = EventRepository.getInstance(applicationContext)
        val settings = repository.settings.value
        if (!settings.isConfigured) {
            return@withContext Result.success()
        }

        val pending = repository.getPendingEvents()
        if (pending.isEmpty()) {
            return@withContext Result.success()
        }

        val exporter = SheetsExporter()
        when (val result = exporter.exportEvents(settings.scriptUrl, settings.secretToken, pending)) {
            is ExportResult.Success -> {
                repository.markSynced(pending.map { it.id }.toSet())
                Result.success()
            }
            is ExportResult.Error -> {
                if (result.isRetryable) Result.retry() else Result.failure()
            }
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "sync_events_to_sheets"

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
        }
    }
}
