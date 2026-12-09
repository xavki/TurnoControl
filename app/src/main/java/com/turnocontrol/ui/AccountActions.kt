package com.turnocontrol.ui

import com.turnocontrol.data.RestoreReview
import com.turnocontrol.data.accounts.AccountRemoval
import com.turnocontrol.data.accounts.RemovalOutcome
import com.turnocontrol.data.accounts.StorageSessionHolder
import com.turnocontrol.data.auth.AuthCoordinator
import com.turnocontrol.data.auth.AuthCoordinatorOutcome
import com.turnocontrol.data.remote.ForegroundSyncScheduler
import com.turnocontrol.data.remote.SyncRun
import com.turnocontrol.data.remote.SyncRunner
import com.turnocontrol.domain.auth.AccountActionResult
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.auth.SignInRequest
import com.turnocontrol.domain.sync.SyncStatus
import javax.inject.Inject

/*
 * 0.4.0 phases 4–6: what the account screen can do once a backend exists. Behind an interface so the screen logic is
 * tested on the JVM with fakes. Closed sign-up (D4-6): there is no "create account" action; the first password is set
 * with an e-mailed code (§4.2).
 */
interface AccountActions {
    suspend fun signIn(email: String, password: CharArray): AuthCoordinatorOutcome
    suspend fun requestCode(email: String): AccountActionResult
    suspend fun signInWithCode(email: String, code: String): AuthCoordinatorOutcome
    suspend fun setPassword(password: CharArray, nonce: String?): AccountActionResult
    suspend fun requestReauthentication(): AccountActionResult
    suspend fun syncNow(): SyncRun
    suspend fun removeFromDevice(confirmLoss: Boolean): RemovalOutcome
    suspend fun deleteAccount(email: String, password: CharArray): RemovalOutcome
    suspend fun restoreReviewRequired(): Boolean
}

class RealAccountActions @Inject constructor(
    private val coordinator: AuthCoordinator,
    private val manager: AuthManager,
    private val runner: SyncRunner,
    private val scheduler: ForegroundSyncScheduler,
    private val removal: AccountRemoval,
    private val storage: StorageSessionHolder,
) : AccountActions {
    override suspend fun signIn(email: String, password: CharArray) = coordinator.signIn(SignInRequest.Email(email.trim(), password))
    override suspend fun requestCode(email: String) = manager.requestCode(email)
    override suspend fun signInWithCode(email: String, code: String) = coordinator.signIn(SignInRequest.EmailCode(email.trim(), code))
    override suspend fun setPassword(password: CharArray, nonce: String?) = manager.changePassword(password, nonce)
    override suspend fun requestReauthentication() = manager.requestReauthentication()
    override suspend fun syncNow(): SyncRun = runner.run().also { coordinator.refreshCounts() }
    override suspend fun removeFromDevice(confirmLoss: Boolean) = removal.removeFromDevice(confirmLoss)
    override suspend fun deleteAccount(email: String, password: CharArray) = removal.deleteAccount(email.trim(), password)
    override suspend fun restoreReviewRequired() = RestoreReview(storage.scope().database, com.turnocontrol.data.accounts.OperationGate()).required()

    /** Keeps the scheduler reachable for the Activity (start / foreground / after saves). */
    fun scheduler() = scheduler
}

/** User-facing texts for the account flows. Never the server's own wording (§6.2). */
internal fun AuthError.accountMessage(): String = when (this) {
    AuthError.InvalidCredentials -> "Correo, contraseña o código incorrectos."
    AuthError.Network -> AccountProblem.NETWORK.message
    AuthError.RateLimited -> "Demasiados intentos. Espera unos minutos y vuelve a probar."
    AuthError.Expired, AuthError.Revoked -> AccountProblem.SESSION_EXPIRED.message
    AuthError.ReauthenticationNeeded -> "Te hemos enviado otro código para confirmar el cambio. Escríbelo junto a la contraseña nueva."
    AuthError.WeakPassword -> "La contraseña es demasiado corta o débil. Usa al menos 10 caracteres."
    AuthError.InvalidState -> "Esta acción no está disponible ahora."
    AuthError.Cancelled -> "Operación cancelada."
    is AuthError.Unknown -> AccountProblem.AUTH_FAILED.message
}

internal fun SyncRun.message(): String = when (this) {
    SyncRun.NotConfigured -> "Esta versión todavía no tiene servidor de sincronización."
    SyncRun.NotAuthorized -> "No se pudo sincronizar: inicia sesión de nuevo o comprueba la conexión."
    is SyncRun.Finished -> when (result.status) {
        SyncStatus.COMPLETED -> if (result.requiresUserDecision) "Sincronizado. Hay ${result.replica.conflicts.size} conflicto(s) que necesitan tu decisión." else "Sincronizado."
        SyncStatus.INTERRUPTED -> "La sincronización se interrumpió. Tus cambios siguen guardados y se enviarán más tarde."
        SyncStatus.AUTH_REQUIRED -> AccountProblem.SESSION_EXPIRED.message
        SyncStatus.REVIEW_REQUIRED -> "Has restaurado una copia: revísala antes de volver a sincronizar."
        SyncStatus.ACCOUNT_MISMATCH, SyncStatus.NOT_LINKED -> "Estos datos no pertenecen a la cuenta con la que has iniciado sesión."
    }
}
