package com.turnocontrol.di

import com.turnocontrol.data.accounts.StorageSessionHolder
import com.turnocontrol.data.auth.AuthCoordinator
import com.turnocontrol.data.auth.EncryptedSessionVault
import com.turnocontrol.data.auth.SessionVaults
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.auth.AuthProvider
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.AuthSession
import com.turnocontrol.domain.auth.RefreshResult
import com.turnocontrol.domain.auth.SignInRequest
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import com.turnocontrol.BuildConfig
import com.turnocontrol.data.accounts.AccountFiles
import com.turnocontrol.data.accounts.AccountRemoval
import com.turnocontrol.data.accounts.SwitchOutcome
import com.turnocontrol.data.remote.BackendConfig
import com.turnocontrol.data.remote.BackendHttp
import com.turnocontrol.data.remote.ForegroundSyncScheduler
import com.turnocontrol.data.remote.GoTrueAuthProvider
import com.turnocontrol.data.remote.SyncRunner
import com.turnocontrol.data.remote.deleteMyAccount
import com.turnocontrol.domain.auth.AuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/*
 * Phase 5E.1 (still true in 0.4.0 phase 1). No e-mail backend client is wired yet (0.4.0 phase 3; e-mail and password
 * only, decision D4-3), so production gets an [AuthProvider] that can never succeed: every attempt is
 * a deterministic, offline failure. This keeps AuthManager/AuthCoordinator fully wired end-to-end in production -
 * ready for a real provider to be swapped in later without touching this module's shape - while guaranteeing nobody
 * can sign in for real today. The account UI's own `providersAvailable = false` is a second, independent gate: even
 * if this provider changes later, the UI stays disabled until that is turned on deliberately.
 */
private object UnconfiguredAuthProvider : AuthProvider {
    override suspend fun signIn(request: SignInRequest): AuthResult = AuthResult.Failure(AuthError.Unknown("provider_not_configured"))
    override suspend fun refresh(session: AuthSession): RefreshResult = RefreshResult.Unreachable
    override suspend fun signOut(session: AuthSession) = Unit
}

@Module @InstallIn(SingletonComponent::class)
object AuthModule {
    @Provides @Singleton fun sessionVault(@ApplicationContext context: android.content.Context): EncryptedSessionVault = SessionVaults.forContext(context)

    @Provides @Singleton fun backendConfig(): BackendConfig = BackendConfig.fromBuildConfig()

    /** Debug builds log requests through the redacting logger; release never logs (§6.2). */
    @Provides @Singleton fun httpClient(): OkHttpClient =
        BackendHttp.client(if (BuildConfig.DEBUG) { line -> android.util.Log.d("TurnoHttp", line) } else null)

    /**
     * 0.4.0: the real GoTrue provider only when this build has a backend (debug/verification with -Pturnocontrol.backendUrl).
     * Release has no URL until the domain exists (D4-9), so it keeps the offline provider; and no build has the
     * INTERNET permission until the network gate (D4-2), so even a configured one fails as "no connection".
     */
    @Provides @Singleton fun authManager(vault: EncryptedSessionVault, config: BackendConfig, http: OkHttpClient): AuthManager =
        AuthManager(if (config.isConfigured) GoTrueAuthProvider(http, config) else UnconfiguredAuthProvider, vault)

    @Provides @Singleton fun authCoordinator(manager: AuthManager, vault: EncryptedSessionVault, storage: StorageSessionHolder): AuthCoordinator =
        AuthCoordinator(manager, vault, storage)

    @Provides @Singleton fun syncRunner(manager: AuthManager, config: BackendConfig, http: OkHttpClient, storage: StorageSessionHolder): SyncRunner =
        SyncRunner(manager, config, http) { storage.scope().sync }

    @Provides @Singleton fun syncScheduler(runner: SyncRunner, coordinator: AuthCoordinator): ForegroundSyncScheduler =
        ForegroundSyncScheduler(CoroutineScope(SupervisorJob() + Dispatchers.IO), runner, onFinished = { coordinator.refreshCounts() },
            beforeRun = { coordinator.ensureRestored() })

    @Provides @Singleton fun accountRemoval(manager: AuthManager, coordinator: AuthCoordinator, storage: StorageSessionHolder, vault: EncryptedSessionVault,
                                            config: BackendConfig, http: OkHttpClient): AccountRemoval = AccountRemoval(
        currentAccount = { (manager.state as? AuthState.Authenticated)?.session?.identity?.accountId },
        pending = { storage.scope().sync.load().let { it.outbox.size to it.conflicts.size } },
        reauthenticate = manager::reauthenticate,
        deleteOnServer = { token -> deleteMyAccount(http, config, token) },
        signOutToGuest = { when (val outcome = coordinator.signOut()) { is SwitchOutcome.Switched -> null; is SwitchOutcome.Busy -> outcome.reason; is SwitchOutcome.Failed -> outcome.reason } },
        files = AccountFiles(storage.layout, vault::clear, storage::isOpen),
    )
}
