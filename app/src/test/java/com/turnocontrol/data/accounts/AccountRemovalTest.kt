package com.turnocontrol.data.accounts

import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.AuthState
import com.turnocontrol.domain.auth.FakeAuthProvider
import com.turnocontrol.domain.auth.FakeAuthProvider.Companion.ACCOUNT_A
import com.turnocontrol.domain.auth.SignInRequest
import com.turnocontrol.domain.sync.SyncTransportException
import java.io.File
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** §7 / phase 6: nothing local is removed unless the server step succeeded; guest data is never touched. */
class AccountRemovalTest {
    @get:Rule val temporary = TemporaryFolder()
    private val now = Instant.parse("2026-12-09T10:00:00Z")
    private val provider = FakeAuthProvider { now }
    private val manager = AuthManager(provider) { now }
    private val layout by lazy { StorageLayout(temporary.root) }
    private var open: StorageNamespace = StorageNamespace.forAccount(ACCOUNT_A)
    private val clearedSessions = mutableListOf<AccountId>()
    private var serverDeletes = 0
    private var serverFails = false
    private var pending = 0 to 0

    private val accountDir by lazy { File(layout.locate(StorageNamespace.forAccount(ACCOUNT_A)).databasePath).parentFile!! }
    private val guestDb by lazy { File(temporary.root, "turnocontrol.db") }

    private fun removal() = AccountRemoval(
        currentAccount = { (manager.state as? AuthState.Authenticated)?.session?.identity?.accountId },
        pending = { pending },
        reauthenticate = manager::reauthenticate,
        deleteOnServer = { if (serverFails) throw SyncTransportException("sin red") else serverDeletes++ },
        signOutToGuest = { open = StorageNamespace.Guest; manager.signOut(); null },
        files = AccountFiles(layout, { clearedSessions += it }, { it == open }),
    )

    private suspend fun prepare() {
        manager.signIn(SignInRequest.Email("ana@example.invalid", "clave-sintetica-a".toCharArray()))
        accountDir.mkdirs()
        File(accountDir, "turnocontrol-acct-x.db").writeText("cuenta"); File(accountDir, "backup-recovery").mkdirs()
        guestDb.writeText("invitado")
    }

    @Test fun removingFromTheDeviceAsksFirstWhenChangesWouldBeLost() = runTest {
        prepare(); pending = 2 to 1
        assertEquals(RemovalOutcome.NeedsConfirmation(2, 1), removal().removeFromDevice(confirmLoss = false))
        assertTrue(accountDir.exists() && manager.state is AuthState.Authenticated)
        assertEquals(RemovalOutcome.Done, removal().removeFromDevice(confirmLoss = true))
        assertFalse(accountDir.exists())
        assertEquals(listOf(ACCOUNT_A), clearedSessions)
        assertEquals("invitado", guestDb.readText())
        assertEquals(AuthState.Guest, manager.state)
        assertEquals(0, serverDeletes) // The account itself stays.
    }

    @Test fun deletingTheAccountNeedsAFreshSignInAndTheServerFirst() = runTest {
        prepare()
        assertEquals(RemovalOutcome.Failed(AuthError.InvalidCredentials), removal().deleteAccount("ana@example.invalid", "mal".toCharArray()))
        // Another account's credentials never authorize deleting this one.
        assertEquals(RemovalOutcome.Failed(AuthError.InvalidCredentials), removal().deleteAccount("bea@example.invalid", "clave-sintetica-b".toCharArray()))
        serverFails = true
        assertEquals(RemovalOutcome.Failed(AuthError.Network), removal().deleteAccount("ana@example.invalid", "clave-sintetica-a".toCharArray()))
        assertTrue("sin borrado en el servidor no se borra nada local", accountDir.exists() && clearedSessions.isEmpty())
        assertTrue(manager.state is AuthState.Authenticated)
        serverFails = false
        val password = "clave-sintetica-a".toCharArray()
        assertEquals(RemovalOutcome.Done, removal().deleteAccount("ana@example.invalid", password))
        assertTrue(password.all { it == '\u0000' })
        assertEquals(1, serverDeletes)
        assertFalse(accountDir.exists())
        assertEquals(listOf(ACCOUNT_A), clearedSessions)
        assertEquals("invitado", guestDb.readText())
    }

    @Test fun theOpenAccountIsNeverErased() = runTest {
        prepare()
        assertThrows(IllegalStateException::class.java) { AccountFiles(layout, {}, { true }).erase(ACCOUNT_A) }
        assertTrue(accountDir.exists())
    }

    @Test fun reauthenticationReplacesTheSessionOfTheSameAccountOnly() = runTest {
        prepare()
        val before = (manager.state as AuthState.Authenticated).session
        val fresh = manager.reauthenticate(SignInRequest.Email("ana@example.invalid", "clave-sintetica-a".toCharArray())) as AuthResult.Success
        assertNotEquals(before.tokens, fresh.session.tokens)
        assertEquals(fresh.session, (manager.state as AuthState.Authenticated).session)
        assertEquals(AuthResult.Failure(AuthError.InvalidCredentials), manager.reauthenticate(SignInRequest.Email("bea@example.invalid", "clave-sintetica-b".toCharArray())))
        assertEquals(fresh.session, (manager.state as AuthState.Authenticated).session)
        manager.signOut()
        assertEquals(AuthResult.Failure(AuthError.InvalidState), manager.reauthenticate(SignInRequest.Email("ana@example.invalid", "clave-sintetica-a".toCharArray())))
    }
}
