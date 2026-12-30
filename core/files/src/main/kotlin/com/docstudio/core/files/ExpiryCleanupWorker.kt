package com.docstudio.core.files

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Periodic WorkManager worker that runs [ExpiryCleaner]. */
class ExpiryCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            ExpiryCleanupEntryPoint::class.java,
        )
        return try {
            entryPoint.expiryCleaner().runCleanup()
            Result.success()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    private companion object {
        const val MAX_RETRIES = 3
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ExpiryCleanupEntryPoint {
    fun expiryCleaner(): ExpiryCleaner
}

/** Schedules hourly cleanup plus an immediate pass at app start. */
@Singleton
class ExpiryCleanupScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun schedule() {
        val workManager = WorkManager.getInstance(context)

        val periodic = PeriodicWorkRequestBuilder<ExpiryCleanupWorker>(1, TimeUnit.HOURS)
            .addTag(CLEANUP_TAG)
            .build()
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodic,
        )

        val immediate = OneTimeWorkRequestBuilder<ExpiryCleanupWorker>()
            .addTag(CLEANUP_TAG)
            .build()
        workManager.enqueueUniqueWork(IMMEDIATE_WORK_NAME, ExistingWorkPolicy.KEEP, immediate)
    }

    private companion object {
        const val PERIODIC_WORK_NAME = "docstudio_expiry_cleanup_periodic"
        const val IMMEDIATE_WORK_NAME = "docstudio_expiry_cleanup_immediate"
        const val CLEANUP_TAG = "expiry_cleanup"
    }
}
