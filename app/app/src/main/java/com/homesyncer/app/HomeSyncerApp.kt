package com.homesyncer.app

import android.app.Application
import android.util.Log
import com.homesyncer.app.data.AppDatabase
import com.homesyncer.app.data.ServerEntity
import com.homesyncer.app.recovery.IconHider
import com.homesyncer.app.sync.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object Bootstrap {
    private const val TAG = "HomeSyncerApp"

    /**
     * Seeds servers with the build-time DEFAULT_SERVER_URL on first launch. Safe to
     * call from the Application and from background workers.
     */
    suspend fun ensureSeeded(application: Application) {
        val dao = AppDatabase.getInstance(application).serverDao()
        if (dao.count() > 0) return
        val url = com.homesyncer.app.util.ServerUrl.normalize(BuildConfig.DEFAULT_SERVER_URL)
            ?: BuildConfig.DEFAULT_SERVER_URL
        dao.addAndActivate(
            ServerEntity(url = url, isActive = true, addedAt = System.currentTimeMillis())
        )
        Log.i(TAG, "server_seeded url=$url")
    }
}

class HomeSyncerApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        IconHider.sync(this)
        appScope.launch {
            try {
                Bootstrap.ensureSeeded(this@HomeSyncerApp)
            } catch (e: Exception) {
                Log.e(TAG, "seed_failed", e)
            }
            SyncScheduler.schedulePeriodic(this@HomeSyncerApp)
            SyncScheduler.enqueueImmediate(this@HomeSyncerApp)
        }
    }

    companion object {
        private const val TAG = "HomeSyncerApp"
    }
}
