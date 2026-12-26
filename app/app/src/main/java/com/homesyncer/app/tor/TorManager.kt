package com.homesyncer.app.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.torproject.jni.TorService

class TorUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One reference to a running embedded Tor session. Close it when the remote work ends. */
class TorLease internal constructor(private val onRelease: () -> Unit) : AutoCloseable {
    private val released = AtomicBoolean(false)

    override fun close() {
        if (released.compareAndSet(false, true)) onRelease()
    }
}

/**
 * Binds the bundled TorService while an onion request needs it and reports the
 * local SOCKS port once Tor has a circuit. The binding is reference counted so
 * concurrent sync and settings requests share one Tor instance.
 */
object TorManager {
    private const val TAG = "HomeSyncerTor"
    const val DEFAULT_TIMEOUT_MS = 120_000L
    private const val POLL_INTERVAL_MS = 500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var appContext: Context? = null
    private var refs = 0
    private var connection: ServiceConnection? = null
    private var service: TorService? = null
    private var ready: CompletableDeferred<Int> = CompletableDeferred()
    private var errorReceiver: BroadcastReceiver? = null

    @Volatile
    private var socksPort: Int? = null

    fun socksPortOrNull(): Int? = socksPort

    suspend fun acquire(context: Context, timeoutMs: Long = DEFAULT_TIMEOUT_MS): TorLease {
        val app = context.applicationContext
        val deferred = synchronized(lock) {
            if (refs == 0) startLocked(app)
            refs++
            ready
        }
        val port = try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            releaseRef()
            Log.w(TAG, "tor_unavailable reason=timeout")
            throw TorUnavailableException("Timed out waiting for Tor", e)
        } catch (e: CancellationException) {
            releaseRef()
            throw e
        } catch (e: Exception) {
            releaseRef()
            val reason = e.message ?: "Tor failed to start"
            Log.w(TAG, "tor_unavailable reason=$reason")
            throw TorUnavailableException(reason, e)
        }
        Log.i(TAG, "tor_ready port=$port")
        return TorLease { releaseRef() }
    }

    private fun startLocked(app: Context) {
        appContext = app
        val deferred = CompletableDeferred<Int>()
        ready = deferred
        socksPort = null
        service = null

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val tor = (binder as? TorService.LocalBinder)?.service
                if (tor == null) {
                    fail(this, deferred, "Unexpected Tor service binder")
                    return
                }
                val accepted = synchronized(lock) {
                    if (connection !== this) {
                        false
                    } else {
                        service = tor
                        true
                    }
                }
                if (!accepted) return
                Log.i(TAG, "tor_service_connected")
                val self = this
                scope.launch { awaitReady(tor, self, deferred) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(lock) {
                    if (connection === this) service = null
                }
                fail(this, deferred, "Tor service disconnected")
            }

            override fun onBindingDied(name: ComponentName?) {
                fail(this, deferred, "Tor service binding died")
            }

            override fun onNullBinding(name: ComponentName?) {
                fail(this, deferred, "Tor service returned no binder")
            }
        }
        connection = conn

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val detail = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                Log.w(TAG, "tor_error_broadcast detail=$detail")
                fail(conn, deferred, detail.ifBlank { "Tor failed to start" })
            }
        }
        try {
            ContextCompat.registerReceiver(
                app,
                receiver,
                IntentFilter(TorService.ACTION_ERROR),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            errorReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "tor_error_receiver_failed message=${e.message}")
        }

        val bound = try {
            app.bindService(
                Intent(app, TorService::class.java),
                conn,
                Context.BIND_AUTO_CREATE
            )
        } catch (e: Exception) {
            Log.w(TAG, "tor_bind_exception message=${e.message}")
            false
        }
        if (!bound) {
            connection = null
            unregisterErrorReceiverLocked(app)
            deferred.completeExceptionally(TorUnavailableException("Couldn't start Tor service"))
            Log.w(TAG, "tor_bind_failed")
        } else {
            Log.i(TAG, "tor_bind_requested")
        }
    }

    private suspend fun awaitReady(
        tor: TorService,
        conn: ServiceConnection,
        deferred: CompletableDeferred<Int>
    ) {
        try {
            while (!deferred.isCompleted) {
                val stillBound = synchronized(lock) {
                    connection === conn && service === tor
                }
                if (!stillBound) return
                val port = tor.getSocksPort()
                if (port > 0) {
                    val established = tor.getInfo("status/circuit-established")
                    if (established?.trim() == "1") {
                        val done = synchronized(lock) {
                            if (connection === conn && !deferred.isCompleted) {
                                socksPort = port
                                deferred.complete(port)
                                true
                            } else {
                                false
                            }
                        }
                        if (done) {
                            Log.i(TAG, "tor_circuit_established port=$port")
                            return
                        }
                    }
                }
                delay(POLL_INTERVAL_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tor_readiness_error message=${e.message}")
            fail(conn, deferred, e.message ?: "Tor failed to start")
        }
    }

    private fun fail(conn: ServiceConnection, deferred: CompletableDeferred<Int>, message: String) {
        synchronized(lock) {
            if (connection === conn) {
                socksPort = null
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(TorUnavailableException(message))
                }
            }
        }
    }

    private fun releaseRef() {
        synchronized(lock) {
            if (refs > 0) refs--
            if (refs == 0) stopLocked()
        }
    }

    private fun stopLocked() {
        val app = appContext
        val conn = connection
        connection = null
        service = null
        socksPort = null
        ready = CompletableDeferred()
        appContext = null
        if (app != null) unregisterErrorReceiverLocked(app)
        if (app != null && conn != null) {
            try {
                app.unbindService(conn)
                Log.i(TAG, "tor_binding_released")
            } catch (e: Exception) {
                Log.w(TAG, "tor_unbind_failed message=${e.message}")
            }
        }
    }

    private fun unregisterErrorReceiverLocked(app: Context) {
        val receiver = errorReceiver ?: return
        errorReceiver = null
        try {
            app.unregisterReceiver(receiver)
        } catch (e: Exception) {
            Log.w(TAG, "tor_error_receiver_unregister_failed message=${e.message}")
        }
    }
}
