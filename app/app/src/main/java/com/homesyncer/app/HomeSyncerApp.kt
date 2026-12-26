package com.homesyncer.app

import android.app.Application
import android.util.Log
import com.homesyncer.app.data.AppDatabase
import com.homesyncer.app.data.ServerEntity
import com.homesyncer.app.recovery.IconHider
import com.homesyncer.app.sync.SyncScheduler
import com.homesyncer.app.util.ServerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object DefaultServers {
    val home: String
        get() = ServerUrl.normalize(BuildConfig.DEFAULT_SERVER_URL) ?: BuildConfig.DEFAULT_SERVER_URL

    val remote: String?
        get() = ServerUrl.normalize(BuildConfig.DEFAULT_REMOTE_URL)?.takeIf { it != home }

    /** Paired LAN and onion URLs point at the same PC and share one device registration. */
    fun peer(url: String): String? {
        val normalized = ServerUrl.normalize(url) ?: return null
        val remoteUrl = remote ?: return null
        return when (normalized) {
            home -> remoteUrl
            remoteUrl -> home
            else -> null
        }
    }
}

object Bootstrap {
    private const val TAG = "HomeSyncerApp"

    /**
     * Seeds the LAN server as active and the remote onion server as inactive on
     * first launch. Safe to call from the Application and from background workers.
     */
    suspend fun ensureSeeded(application: Application) {
        val dao = AppDatabase.getInstance(application).serverDao()
        if (dao.count() > 0) return
        val now = System.currentTimeMillis()
        val homeUrl = DefaultServers.home
        dao.insert(ServerEntity(url = homeUrl, isActive = true, addedAt = now))
        DefaultServers.remote?.let { remoteUrl ->
            dao.insert(ServerEntity(url = remoteUrl, isActive = false, addedAt = now + 1))
        }
        Log.i(TAG, "servers_seeded home=$homeUrl remote=${DefaultServers.remote}")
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
