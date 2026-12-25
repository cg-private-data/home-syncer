package com.homesyncer.app.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.homesyncer.app.Bootstrap
import com.homesyncer.app.HomeSyncerApp
import com.homesyncer.app.data.AppDatabase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? HomeSyncerApp
        if (app != null) {
            try {
                Bootstrap.ensureSeeded(app)
            } catch (e: Exception) {
                Log.w(TAG, "bootstrap_seed_failed message=${e.message}")
            }
        }
        val db = AppDatabase.getInstance(applicationContext)
        return try {
            when (SyncEngine(applicationContext, db).run()) {
                SyncOutcome.SUCCESS -> Result.success()
                SyncOutcome.RETRY -> Result.retry()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "worker_failed", e)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "HomeSyncerSync"
    }
}

object SyncScheduler {
    const val PERIODIC_NAME = "home-syncer-periodic"
    const val IMMEDIATE_NAME = "home-syncer-immediate"

    /** Hourly periodic wakes keep standby drain and heat low. */
    const val PERIODIC_INTERVAL_MINUTES = 60L

    private val networkConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(
            PERIODIC_INTERVAL_MINUTES,
            TimeUnit.MINUTES
        )
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    /**
     * [replace] = false keeps an already queued/running sync (safe on resume);
     * [replace] = true restarts it, used after server switches or rule changes.
     */
    fun enqueueImmediate(context: Context, replace: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(networkConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_NAME,
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }
}
