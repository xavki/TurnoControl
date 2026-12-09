package com.turnocontrol.ui

import com.turnocontrol.data.RestoreReview
import com.turnocontrol.data.SyncCapture
import com.turnocontrol.data.accounts.AccountLinker
import com.turnocontrol.data.accounts.OperationGate
import com.turnocontrol.data.accounts.StorageSessionHolder
import com.turnocontrol.data.remote.BackendConfig
import com.turnocontrol.data.remote.ForegroundSyncScheduler
import com.turnocontrol.data.remote.SyncRunner
import com.turnocontrol.domain.auth.AccountId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the Activity needs for synchronization, conflicts, the review after a restore and linking (0.4.0 phases 4–5).
 * Every backend is built for the storage scope that is active when its screen opens.
 */
@Singleton
class AccountServices @Inject constructor(
    private val config: BackendConfig,
    private val storage: StorageSessionHolder,
    private val gate: OperationGate,
    private val runner: SyncRunner,
    private val scheduler: ForegroundSyncScheduler,
) {
    fun onForeground() { if (config.isConfigured) scheduler.onForeground() }

    fun listenForLocalChanges() { if (config.isConfigured) SyncCapture.listener = { scheduler.onLocalChange() } }

    fun conflictBackend(): ConflictBackend = SyncStoreConflictBackend(storage.scope().sync)

    fun reviewBackend(): LinkingBackend = RestoreReviewBackend(RestoreReview(storage.scope().database, gate)) { runner.transport() }

    /** First-time linking: the guest database is opened for reading only; the account is the open one. */
    fun linkingBackend(): LinkingBackend = object : LinkingBackend {
        private var real: LinkingBackend? = null
        private suspend fun backend(): LinkingBackend = real ?: run {
            val scope = storage.scope()
            val account = scope.sync.linkedAccount()?.let(AccountId::parse) ?: throw IllegalStateException("No hay ninguna cuenta abierta.")
            AccountLinkingBackend(storage.openGuestForReading(), scope.session, account, AccountLinker(gate)).also { real = it }
        }
        override suspend fun recover() = backend().recover()
        override suspend fun preview() = backend().preview()
        override suspend fun apply(planId: String, decisions: Map<com.turnocontrol.domain.sync.RecordKey, com.turnocontrol.domain.sync.Resolution>, acknowledgeReplacements: Boolean) =
            backend().apply(planId, decisions, acknowledgeReplacements)
    }
}
