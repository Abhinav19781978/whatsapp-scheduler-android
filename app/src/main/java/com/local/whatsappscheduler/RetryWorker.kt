package com.local.whatsappscheduler

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf

class RetryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getString(KEY_SCHEDULE_ID) ?: return Result.failure()
        val intent = Intent(applicationContext, SendForegroundService::class.java).apply {
            putExtra(SendForegroundService.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(SendForegroundService.EXTRA_IS_TEST, false)
        }
        ContextCompat.startForegroundService(applicationContext, intent)
        return Result.success()
    }

    companion object {
        const val KEY_SCHEDULE_ID = "schedule_id"

        fun enqueueWhenOnline(context: Context, scheduleId: String) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<RetryWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_SCHEDULE_ID to scheduleId))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("retry_$scheduleId", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
