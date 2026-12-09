package com.turnocontrol.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.turnocontrol.data.accounts.StorageBusyException
import com.turnocontrol.data.accounts.SwitchOutcome
import com.turnocontrol.data.auth.AuthCoordinator
import com.turnocontrol.data.auth.AuthCoordinatorOutcome
import com.turnocontrol.data.accounts.RemovalOutcome
import com.turnocontrol.domain.auth.AccountActionResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * Optional-account interface (phase 4B.4; real flows in 0.4.0 phases 4–6). Honest by construction: in a build without
 * a backend (release until the domain exists, D4-9) the e-mail actions stay visibly unavailable and the screen only
 * reports "Sin cuenta". With a backend, it offers e-mail sign-in, the first/forgotten password by code (closed
 * sign-up, D4-6: no "create account"), synchronization, conflicts, review after restore, linking, removing this
 * account's data from the device and deleting the account.
 */

/** What the account screen shows. Synthetic states are only constructed in tests until a real provider exists. */
sealed interface AccountUiState {
    data object Guest : AccountUiState
    /** Only values the local data actually provides; no remote status or synchronization time is shown. */
    data class Authenticated(val maskedEmail: String, val provider: String, val pendingChanges: Int?, val conflicts: Int? = null) : AccountUiState
    data class Expired(val maskedEmail: String) : AccountUiState
}

enum class AccountProblem(val message: String) {
    AUTH_FAILED("No se pudo iniciar sesión. Comprueba los datos e inténtalo de nuevo."),
    SESSION_EXPIRED("Tu sesión ha caducado. Tus datos siguen en este dispositivo; inicia sesión de nuevo para sincronizar."),
    NETWORK("No hay conexión. Puedes seguir usando la app; vuelve a intentarlo más tarde."),
    SWITCH_BLOCKED("No se puede cambiar de cuenta ahora. Tus datos actuales no se han modificado."),
    PENDING_OPERATION("Espera a que termine el guardado, la restauración o la sincronización en curso y vuelve a intentarlo."),
    STORAGE("No se pudieron abrir los datos de la cuenta. Se mantienen los datos actuales."),
}

/** Pure presentation, so every text and enabled state is testable on the JVM. */
data class AccountPresentation(
    val status: String, val explanation: String, val providersEnabled: Boolean, val providerNote: String?,
    val showContinueWithoutAccount: Boolean, val showSignOut: Boolean, val details: List<String>,
)

/**
 * The definitive 0.4.0 release is local only (owner decision, project closure): no server, no INTERNET permission.
 * The synchronization code is present and tested but inactive; builds with a backend show the real account flows.
 */
const val ACCOUNTS_RELEASE = "Sincronización no activada en esta versión"
const val PROVIDERS_UNAVAILABLE = "$ACCOUNTS_RELEASE. TurnoControl funciona por completo sin cuenta, sin Internet y sin servidor."

fun AccountUiState.presentation(providersAvailable: Boolean): AccountPresentation = when (this) {
    AccountUiState.Guest -> AccountPresentation("Sin cuenta",
        if (providersAvailable) "Tus datos se guardan en este dispositivo. Con una cuenta (la da de alta el responsable de TurnoControl) puedes sincronizarlos con tus otros dispositivos."
        else "Tus datos se guardan solo en este dispositivo. No necesitas cuenta para usar ninguna función de TurnoControl.",
        providersAvailable, PROVIDERS_UNAVAILABLE.takeUnless { providersAvailable }, showContinueWithoutAccount = true, showSignOut = false, details = emptyList())
    is AccountUiState.Authenticated -> AccountPresentation("Sesión iniciada como $maskedEmail",
        "Los datos de esta cuenta se guardan aparte de los datos sin cuenta.", providersEnabled = false, providerNote = null,
        showContinueWithoutAccount = false, showSignOut = true,
        details = listOfNotNull("Acceso con $provider", "Sincronización: no activada en esta versión".takeUnless { providersAvailable }, pendingChanges?.let { "Cambios pendientes de sincronizar: $it" },
            conflicts?.takeIf { it > 0 }?.let { "Conflictos sin resolver: $it" }))
    is AccountUiState.Expired -> AccountPresentation("Sesión caducada ($maskedEmail)", AccountProblem.SESSION_EXPIRED.message,
        providersAvailable, PROVIDERS_UNAVAILABLE.takeUnless { providersAvailable }, showContinueWithoutAccount = false, showSignOut = true, details = emptyList())
}

/**
 * [restartRequired] is a one-shot event: storage moved to another namespace, so every Activity-scoped ViewModel still
 * holds the previous scope's repositories (now closed). The Activity must restart the task (AccountSwitchRestart).
 */
data class AccountScreenState(val account: AccountUiState = AccountUiState.Guest, val providersAvailable: Boolean = false,
    val busy: Boolean = false, val message: String? = null, val restartRequired: Boolean = false,
    /** Code flow (§4.2): the address the code went to, and when a new one may be requested (epoch millis). */
    val codeSentTo: String? = null, val resendAt: Long = 0,
    /** Signed in with a code: the user now chooses a password; the restart waits until this is done or skipped. */
    val choosePassword: Boolean = false,
    /** «Quitar los datos» found unsent changes or conflicts: asks again before losing them. */
    val confirmRemoval: RemovalOutcome.NeedsConfirmation? = null,
    val reviewRequired: Boolean = false)

@HiltViewModel
class AccountViewModel internal constructor(
    initial: AccountUiState,
    providersAvailable: Boolean,
    /** Future: switches storage to the guest namespace. Null while no account system is active. */
    private val signOutAction: (suspend () -> SwitchOutcome)?,
    /** 0.4.0 flows; null in builds without a backend. */
    private val actions: AccountActions? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    /**
     * Production (phase 5E.1): the real AuthCoordinator is wired end-to-end (sign-out really switches storage back to
     * guest, restoreOnStart() really re-derives the state from whatever is on disk), but `providersAvailable` stays
     * false because no Google/email provider exists yet (AuthModule's AuthCoordinator can never actually reach
     * Authenticated in production: its AuthProvider always fails). This is why this can keep saying "Sin cuenta" by
     * construction today, while already being the exact path a future real provider plugs into without any further
     * ViewModel or UI change.
     */
    /** [real] is only created in a build with a backend. */
    @Inject constructor(coordinator: AuthCoordinator, config: com.turnocontrol.data.remote.BackendConfig, real: dagger.Lazy<RealAccountActions>) :
        this(AccountUiState.Guest, providersAvailable = config.isConfigured, signOutAction = coordinator::signOut, actions = if (config.isConfigured) real.get() else null) {
        viewModelScope.launch { coordinator.ensureRestored() }
        viewModelScope.launch { coordinator.state.collect { account -> mutable.update { it.copy(account = account) }; refreshReview() } }
    }

    private suspend fun refreshReview() {
        val review = runCatching { actions?.restoreReviewRequired() }.getOrNull() == true
        mutable.update { it.copy(reviewRequired = review) }
    }

    /** Runs one account action with the busy flag; [block] returns the message to show (or null). */
    private fun act(block: suspend (AccountActions) -> String?) {
        val a = actions ?: return
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = try { block(a) } catch (e: CancellationException) { throw e }
                catch (e: StorageBusyException) { AccountProblem.PENDING_OPERATION.message }
                catch (e: Exception) { AccountProblem.STORAGE.message }
            mutable.update { it.copy(busy = false, message = message ?: it.message) }
        }
    }

    private fun signedIn(outcome: AuthCoordinatorOutcome, thenChoosePassword: Boolean): String? = when (outcome) {
        // A3: storage moved to the account; every screen must be rebuilt on it (unless a password is chosen first).
        AuthCoordinatorOutcome.Success -> { mutable.update { it.copy(choosePassword = thenChoosePassword, restartRequired = !thenChoosePassword, codeSentTo = null) }
            if (thenChoosePassword) "Código correcto. Elige tu contraseña." else null }
        is AuthCoordinatorOutcome.Busy -> "${AccountProblem.SWITCH_BLOCKED.message} ${outcome.reason}"
        is AuthCoordinatorOutcome.Failed -> outcome.error.accountMessage()
    }

    fun signIn(email: String, password: CharArray) = act { signedIn(it.signIn(email, password), thenChoosePassword = false) }

    /** «¿Primera vez o has olvidado la contraseña?»: the answer never reveals whether the account exists. */
    fun requestCode(email: String) {
        if (email.isBlank() || clock() < state.value.resendAt) return
        act { a ->
            when (val r = a.requestCode(email)) {
                AccountActionResult.Done -> { mutable.update { it.copy(codeSentTo = email.trim(), resendAt = clock() + RESEND_MILLIS) }
                    "Si ese correo tiene cuenta, te hemos enviado un código. Caduca en 15 minutos." }
                is AccountActionResult.Failed -> r.error.accountMessage()
            }
        }
    }

    fun signInWithCode(code: String) {
        val email = state.value.codeSentTo ?: return
        act { signedIn(it.signInWithCode(email, code), thenChoosePassword = true) }
    }

    fun cancelCode() = mutable.update { it.copy(codeSentTo = null) }

    /** After a code sign-in, or from the account screen (an old session needs the e-mailed [nonce]). */
    fun setPassword(password: CharArray, nonce: String? = null) = act { a ->
        when (val r = a.setPassword(password, nonce?.takeIf { it.isNotBlank() })) {
            AccountActionResult.Done -> { val restart = state.value.choosePassword
                mutable.update { it.copy(choosePassword = false, restartRequired = restart || it.restartRequired) }; "Contraseña guardada." }
            is AccountActionResult.Failed -> { if (r.error == com.turnocontrol.domain.auth.AuthError.ReauthenticationNeeded) a.requestReauthentication(); r.error.accountMessage() }
        }
    }

    fun skipPassword() = mutable.update { it.copy(choosePassword = false, restartRequired = true) }

    fun syncNow() = act { it.syncNow().message().also { refreshReview() } }

    /** «Cerrar sesión y quitar los datos de este dispositivo» (§7). */
    fun removeFromDevice(confirmLoss: Boolean = false) = act { a ->
        when (val r = a.removeFromDevice(confirmLoss)) {
            RemovalOutcome.Done -> { mutable.update { it.copy(account = AccountUiState.Guest, confirmRemoval = null, restartRequired = true) }
                "Has cerrado la sesión y se han quitado los datos de la cuenta de este dispositivo. La cuenta sigue existiendo." }
            is RemovalOutcome.NeedsConfirmation -> { mutable.update { it.copy(confirmRemoval = r) }; null }
            is RemovalOutcome.Failed -> r.error.accountMessage()
            is RemovalOutcome.Busy -> "${AccountProblem.SWITCH_BLOCKED.message} ${r.reason}"
        }
    }

    fun cancelRemoval() = mutable.update { it.copy(confirmRemoval = null) }

    /** Account deletion (§7): the password again (the server demands a recent sign-in), then everything goes. */
    fun deleteAccount(email: String, password: CharArray) = act { a ->
        when (val r = a.deleteAccount(email, password)) {
            RemovalOutcome.Done -> { mutable.update { it.copy(account = AccountUiState.Guest, restartRequired = true) }
                "Cuenta eliminada. Sus datos se han borrado del servidor y de este dispositivo. Tus datos sin cuenta siguen aquí." }
            is RemovalOutcome.Failed -> "No se ha eliminado nada. ${r.error.accountMessage()}"
            is RemovalOutcome.Busy -> "La cuenta se ha eliminado, pero no se pudieron quitar sus datos de este dispositivo ahora: ${r.reason}"
            is RemovalOutcome.NeedsConfirmation -> null
        }
    }

    private val mutable = MutableStateFlow(AccountScreenState(initial, providersAvailable))
    val state = mutable.asStateFlow()

    fun dismissMessage() = mutable.update { it.copy(message = null) }
    fun consumeRestart() = mutable.update { it.copy(restartRequired = false) }

    /** Sign-out keeps the account's data on disk and returns to the guest data; a refusal changes nothing. */
    fun signOut() {
        val action = signOutAction ?: return
        if (state.value.busy || state.value.account == AccountUiState.Guest) return
        mutable.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = try {
                when (val outcome = action()) {
                    is SwitchOutcome.Switched -> { mutable.update { it.copy(account = AccountUiState.Guest, restartRequired = true) }; "Has cerrado la sesión. Los datos de la cuenta siguen guardados en este dispositivo." }
                    is SwitchOutcome.Busy -> "${AccountProblem.SWITCH_BLOCKED.message} ${outcome.reason}"
                    is SwitchOutcome.Failed -> AccountProblem.STORAGE.message
                }
            } catch (e: CancellationException) { throw e }
            catch (e: StorageBusyException) { AccountProblem.PENDING_OPERATION.message }
            catch (e: Exception) { AccountProblem.STORAGE.message }
            mutable.update { it.copy(busy = false, message = message) }
        }
    }
}

/** Short status card for Settings; opens the account screen. */
@Composable
fun AccountSummaryCard(model: AccountViewModel, onOpen: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val presentation = state.account.presentation(state.providersAvailable)
    Card(Modifier.fillMaxWidth().testTag("account-summary")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Cuenta", style = MaterialTheme.typography.titleMedium)
            Text(presentation.status, style = MaterialTheme.typography.bodyLarge)
            if (!state.providersAvailable) Text(ACCOUNTS_RELEASE, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("account-summary-availability"))
            OutlinedButton(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Opciones de cuenta") }
        }
    }
}

@Composable
fun AccountScreen(model: AccountViewModel, onBack: () -> Unit, onConflicts: () -> Unit = {}, onReview: () -> Unit = {}, onLink: () -> Unit = {}) {
    val state by model.state.collectAsStateWithLifecycle()
    AccountContent(state, onBack = onBack, onSignOut = model::signOut, onDismiss = model::dismissMessage,
        flows = AccountFlows(model, onConflicts, onReview, onLink))
}

/** Callbacks of the 0.4.0 flows; absent (null) in builds without a backend. */
class AccountFlows(val model: AccountViewModel, val onConflicts: () -> Unit, val onReview: () -> Unit, val onLink: () -> Unit)

const val RESEND_MILLIS = 60_000L

@Composable
fun AccountContent(state: AccountScreenState, onBack: () -> Unit, onSignOut: () -> Unit, onDismiss: () -> Unit, flows: AccountFlows? = null) {
    val presentation = state.account.presentation(state.providersAvailable)
    val colors = MaterialTheme.colorScheme
    // After a code sign-in, storage already moved to the account but the task restart waits for the password: going
    // back now would reach screens still bound to the closed guest database. Back is blocked until saved or skipped.
    androidx.activity.compose.BackHandler(enabled = state.choosePassword) {}
    Column(Modifier.fillMaxSize()) {
        TurnoTopBar("Cuenta", onBack = onBack.takeUnless { state.choosePassword })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(presentation.status, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("account-status"))
            Text(presentation.explanation, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            presentation.details.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            state.message?.let { message ->
                Card(colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(message, modifier = Modifier.testTag("account-message").announced())
                        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Entendido") }
                    }
                }
            }
            if (state.providersAvailable && flows != null) {
                AccountFlowsContent(state, flows)
            } else if (state.account !is AccountUiState.Authenticated) {
                val signIn = if (state.account is AccountUiState.Expired) "Iniciar sesión de nuevo" else "Iniciar sesión"
                Button(onClick = {}, enabled = presentation.providersEnabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-signin")
                    .semantics { contentDescription = if (presentation.providersEnabled) signIn else "$signIn, ${ACCOUNTS_RELEASE.lowercase()}" }) { Text(signIn) }
                if (state.account == AccountUiState.Guest) OutlinedButton(onClick = {}, enabled = presentation.providersEnabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-create")
                    .semantics { contentDescription = if (presentation.providersEnabled) "Crear cuenta" else "Crear cuenta, ${ACCOUNTS_RELEASE.lowercase()}" }) { Text("Crear cuenta") }
                presentation.providerNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.testTag("account-provider-note")) }
            }
            if (presentation.showContinueWithoutAccount) {
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-guest")) { Text("Continuar sin cuenta") }
            }
            if (state.account is AccountUiState.Authenticated && flows == null) {
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-switch")
                    .semantics { contentDescription = "Cambiar de cuenta, ${ACCOUNTS_RELEASE.lowercase()}" }) { Text("Cambiar de cuenta") }
            }
            if (presentation.showSignOut) {
                OutlinedButton(onClick = onSignOut, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("account-signout")) { Text("Cerrar sesión") }
                Text("Al cerrar sesión, los datos de la cuenta se quedan guardados en este dispositivo y vuelves a los datos sin cuenta.",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
