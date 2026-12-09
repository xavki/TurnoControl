package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.sync.SyncResult
import com.turnocontrol.domain.sync.SyncStatus
import com.turnocontrol.domain.sync.SyncTransport
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/*
 * Runs synchronization in the app (0.4.0 phase 5). Production stays inert until the network gate (decision D4-2) and
 * a backend URL (D4-9) exist: without a configured backend nothing is attempted, and without the INTERNET permission
 * every call fails as "no connection" (the engine keeps everything for the next attempt).
 */

/** Why a pass did not run, or how it ended. */
sealed interface SyncRun {
    /** No backend configured in this build (release until the domain exists). */
    data object NotConfigured : SyncRun
    /** Not signed in, or the session cannot authorize right now (offline refresh, expired). */
    data object NotAuthorized : SyncRun
    data class Finished(val result: SyncResult) : SyncRun
}

class SyncRunner(
    private val manager: AuthManager,
    private val config: BackendConfig,
    private val http: OkHttpClient,
    /** The active database's synchronization store, resolved at call time (it changes with the account). */
    private val store: () -> com.turnocontrol.data.SyncStore,
) {
    private val running = Mutex()

    /** A transport bound to the signed-in account, or null when none can be used now. */
    suspend fun transport(): SyncTransport? {
        if (!config.isConfigured) return null
        val authorized = manager.authorize() ?: return null
        return manager.bind(authorized) { token -> RpcSyncTransport(http, config, token, authorized.accountId) }
    }

    /** One pass; concurrent requests wait for the running one instead of starting a second. */
    suspend fun run(): SyncRun = running.withLock {
        if (!config.isConfigured) return@withLock SyncRun.NotConfigured
        val transport = transport() ?: return@withLock SyncRun.NotAuthorized
        SyncRun.Finished(try { store().synchronize(transport) } catch (e: SyncUnauthorizedException) {
            SyncResult(store().load(), SyncStatus.AUTH_REQUIRED, e.message)
        } catch (e: SyncTransportException) { SyncResult(store().load(), SyncStatus.INTERRUPTED, e.message) })
    }
}

/**
 * When to synchronize while the app is in use: on start, on return to the foreground and shortly after a local save
 * (debounced, so a burst of edits is one pass). Background sync with WorkManager is NOT here: it adds WAKE_LOCK,
 * RECEIVE_BOOT_COMPLETED and FOREGROUND_SERVICE to the manifest, which is part of the network gate (§10, phase 2).
 */
class ForegroundSyncScheduler(
    private val scope: CoroutineScope,
    private val runner: SyncRunner,
    private val debounceMillis: Long = 3_000,
    private val onFinished: suspend (SyncRun) -> Unit = {},
    /** Runs before every pass (the app restores the stored session first). */
    private val beforeRun: suspend () -> Unit = {},
) {
    private var pending: Job? = null

    /** App start or back in the foreground: synchronize now. */
    fun onForeground() = schedule(0)

    /** After a local save: synchronize soon, once per burst of edits. */
    fun onLocalChange() = schedule(debounceMillis)

    @Synchronized private fun schedule(delayMillis: Long) {
        pending?.cancel()
        pending = scope.launch {
            if (delayMillis > 0) delay(delayMillis)
            beforeRun()
            onFinished(runner.run())
        }
    }
}
