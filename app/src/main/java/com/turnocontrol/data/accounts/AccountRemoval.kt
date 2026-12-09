package com.turnocontrol.data.accounts

import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.SignInRequest
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import java.io.File

/*
 * 0.4.0 phase 6 (docs/ARQUITECTURA_0.4.0.md §7): "Cerrar sesión y quitar los datos de este dispositivo" and account
 * deletion. Order is what makes them safe:
 *  1. (deletion only) the server deletes the account; if that fails, NOTHING local is touched;
 *  2. storage switches back to the guest database (the account's database is closed);
 *  3. only then the account's files on this device are removed: its database, recovery and linking directory, its
 *     session file and its Keystore key. Guest data is never read, changed or deleted.
 */

/** Removes one account's files from this device. Refuses to run while that account's storage is the open one. */
class AccountFiles(private val layout: StorageLayout, private val clearSession: (AccountId) -> Unit, private val isOpen: (StorageNamespace) -> Boolean) {
    fun erase(account: AccountId) {
        val namespace = StorageNamespace.forAccount(account)
        check(!isOpen(namespace)) { "Los datos de esta cuenta siguen abiertos." }
        val location = layout.locate(namespace)
        val directory = File(location.databasePath).parentFile!!
        // The account directory holds the database (and its -wal/-shm), the recovery copies and the linking journal.
        check(directory.name == (namespace as StorageNamespace.Account).key && directory.parentFile?.name == "accounts") { "Ruta de cuenta inesperada." }
        directory.deleteRecursively()
        clearSession(account)
    }
}

sealed interface RemovalOutcome {
    data object Done : RemovalOutcome
    /** Unsent changes or a failed last synchronization: the user must confirm that they will be lost. */
    data class NeedsConfirmation(val pendingChanges: Int, val conflicts: Int) : RemovalOutcome
    data class Failed(val error: AuthError) : RemovalOutcome
    data class Busy(val reason: String) : RemovalOutcome
}

class AccountRemoval(
    private val currentAccount: suspend () -> AccountId?,
    /** Outgoing changes and open conflicts of the active (account) database. */
    private val pending: suspend () -> Pair<Int, Int>,
    private val reauthenticate: suspend (SignInRequest) -> AuthResult,
    /** Server-side deletion with a fresh access token; throws SyncTransportException / SyncUnauthorizedException. */
    private val deleteOnServer: suspend (accessToken: String) -> Unit,
    /** Back to the guest database and the signed-out state; returns a reason when refused (busy). */
    private val signOutToGuest: suspend () -> String?,
    private val files: AccountFiles,
) {
    /** §7: sign out and remove this account's data from this device. The account and its server data stay. */
    suspend fun removeFromDevice(confirmLoss: Boolean): RemovalOutcome {
        val account = currentAccount() ?: return RemovalOutcome.Failed(AuthError.InvalidState)
        val (changes, conflicts) = pending()
        if ((changes > 0 || conflicts > 0) && !confirmLoss) return RemovalOutcome.NeedsConfirmation(changes, conflicts)
        signOutToGuest()?.let { return RemovalOutcome.Busy(it) }
        files.erase(account)
        return RemovalOutcome.Done
    }

    /** §7: delete the account on the server (fresh sign-in first), then everything of it on this device. */
    suspend fun deleteAccount(email: String, password: CharArray): RemovalOutcome {
        val account = currentAccount() ?: run { password.fill('\u0000'); return RemovalOutcome.Failed(AuthError.InvalidState) }
        val fresh = when (val r = reauthenticate(SignInRequest.Email(email, password))) {
            is AuthResult.Failure -> return RemovalOutcome.Failed(r.error)
            is AuthResult.Success -> r.session
        }
        try { deleteOnServer(fresh.tokens.accessToken) }
        catch (e: SyncUnauthorizedException) { return RemovalOutcome.Failed(AuthError.Expired) }
        catch (e: SyncTransportException) { return RemovalOutcome.Failed(AuthError.Network) }
        // The account no longer exists: whatever happens below, the server side is done.
        signOutToGuest()?.let { return RemovalOutcome.Busy(it) }
        files.erase(account)
        return RemovalOutcome.Done
    }
}
