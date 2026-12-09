package com.turnocontrol.domain.auth

import com.turnocontrol.domain.sync.*
import com.turnocontrol.domain.auth.FakeAuthProvider.Companion.ACCOUNT_A
import com.turnocontrol.domain.auth.FakeAuthProvider.Companion.ACCOUNT_B
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AuthManagerTest {
    private var now = Instant.parse("2026-12-01T10:00:00Z")
    private val provider = FakeAuthProvider { now }
    private val saved = mutableListOf<AuthSession>()
    private val cleared = mutableListOf<AccountId>()
    private val persistence = object : SessionPersistence {
        override fun save(session: AuthSession) { saved += session }
        override fun clear(account: AccountId) { cleared += account }
    }
    private val auth = AuthManager(provider, persistence) { now }
    private fun email(account: String, password: String) = SignInRequest.Email(account, password.toCharArray())
    private val signInA get() = email("ana@example.invalid", "clave-sintetica-a")
    private val signInB get() = email("bea@example.invalid", "clave-sintetica-b")
    private fun AuthState.account() = (this as AuthState.Authenticated).session.identity.accountId
    private val session get() = (auth.state as AuthState.Authenticated).session
    private fun afterAccessExpiry() { now = now.plusSeconds(FakeAuthProvider.SESSION_SECONDS + 1) }

    /** A transport that records the access token of every call and answers with an empty page. */
    private inner class Recorder(var unauthorizedCalls: Int = 0) {
        val tokens = mutableListOf<String>()
        fun connect(token: String): SyncTransport = object : SyncTransport {
            override val accountId = ACCOUNT_A.value
            override suspend fun push(deviceId: String, changes: List<PushRequest>): List<PushResult> = emptyList()
            override suspend fun pull(since: Long, limit: Int): PullPage {
                tokens += token
                if (unauthorizedCalls > 0) { unauthorizedCalls--; throw SyncUnauthorizedException() }
                return PullPage(emptyList(), since, false)
            }
        }
    }

    @Test fun startsAsGuestAndCannotAuthorizeAnything() = runTest {
        assertEquals(AuthState.Guest, auth.state)
        assertNull(auth.authorize())
    }

    @Test fun emailAndGoogleSignInAuthenticateTheServerIdentity() = runTest {
        assertEquals(ACCOUNT_A, auth.signIn(signInA).account())
        assertNotNull(auth.authorize())
        auth.signOut()
        val google = auth.signIn(SignInRequest.Google("google-token-b", rawNonce = "nonce-sintetico"))
        assertEquals(ACCOUNT_B, google.account())
        assertEquals(AuthMethod.GOOGLE, (google as AuthState.Authenticated).session.identity.method)
    }

    @Test fun failuresLeaveTheAppWhereItWasAndClearThePassword() = runTest {
        val wrong = email("ana@example.invalid", "otra")
        assertEquals(AuthState.Failed(AuthError.InvalidCredentials, AuthState.Guest), auth.signIn(wrong))
        assertTrue(wrong.password.all { it == '\u0000' }) // Cleared after the attempt.
        assertEquals(AuthState.Failed(AuthError.Cancelled, AuthState.Guest), auth.signIn(SignInRequest.Google("cancelled", "n")))
        provider.offline = true
        assertEquals(AuthState.Failed(AuthError.Network, AuthState.Guest), auth.signIn(signInA))
        assertNull(auth.authorize())
        provider.offline = false
        assertEquals(ACCOUNT_A, auth.signIn(signInA).account()) // Retry after a failure works.
    }

    @Test fun signingInWhileAuthenticatedIsRejectedWithoutSideEffects() = runTest {
        auth.signIn(signInA)
        val result = auth.signIn(signInB)
        assertEquals(AuthError.InvalidState, (result as AuthState.Failed).error)
        assertEquals(ACCOUNT_A, result.fallback.account())
        assertNotNull(auth.authorize()) // A is still valid.
    }

    @Test fun signOutIsOfflineSafeAndIdempotent() = runTest {
        auth.signIn(signInA)
        provider.offline = true
        assertEquals(AuthState.Guest, auth.signOut())
        assertEquals(AuthState.Guest, auth.signOut()) // Repeated sign-out is a no-op.
        assertEquals(listOf(ACCOUNT_A), provider.signedOut)
        assertEquals(listOf(ACCOUNT_A), cleared) // The local pair is always deleted.
        assertNull(auth.authorize())
    }

    @Test fun switchingAccountsReplacesTheSessionOrKeepsTheOriginal() = runTest {
        auth.signIn(signInA)
        val failed = auth.switchAccount(email("bea@example.invalid", "mal"))
        assertEquals(ACCOUNT_A, (failed as AuthState.Failed).fallback.account()) // Failed switch: still A.
        assertEquals(ACCOUNT_B, auth.switchAccount(signInB).account())
        assertEquals(listOf(ACCOUNT_A), provider.signedOut) // A's session ended.
        auth.signOut()
        assertEquals(AuthError.InvalidState, (auth.switchAccount(signInA) as AuthState.Failed).error) // A guest cannot "switch".
    }

    @Test fun onlyTheServerEndsASessionAndOnlyTheSameAccountRenews() = runTest {
        auth.signIn(signInA)
        val first = session
        // Server-side expiry (inactivity): detected by the next refresh, not by the clock.
        provider.expire(first)
        assertEquals(AuthState.SessionExpired(first.identity, ExpiryReason.EXPIRED), auth.refreshValidity())
        assertNull(auth.authorize())
        assertTrue(cleared.isEmpty()) // An expired session keeps its identity for "sign in again" (same account only).
        // Renewing with another account is refused (that would be a silent switch) and its session is ended.
        assertEquals(AuthError.InvalidState, (auth.signIn(signInB) as AuthState.Failed).error)
        assertEquals(listOf(ACCOUNT_B), provider.signedOut)
        assertEquals(ACCOUNT_A, auth.signIn(signInA).account())
        provider.revoke(session)
        assertEquals(ExpiryReason.REVOKED, (auth.refreshValidity() as AuthState.SessionExpired).reason)
        assertEquals(listOf(ACCOUNT_A), cleared) // A revoked session is never kept.
        assertNull(auth.authorize())
    }

    @Test fun expiringOfflineNeverEndsTheSession() = runTest {
        auth.signIn(signInA)
        val original = session
        afterAccessExpiry()
        assertEquals(SessionValidity.NEEDS_REFRESH, auth.validity(original))
        provider.offline = true
        assertTrue(auth.refreshValidity() is AuthState.Authenticated) // Still signed in, data still visible.
        assertNull(auth.authorize()) // But nothing can be sent until a refresh succeeds.
        now = now.plus(Duration.ofDays(400))
        assertTrue(auth.refreshValidity() is AuthState.Authenticated)
        // A session restored from storage after a long time offline is restored as it was.
        val restarted = AuthManager(provider, persistence) { now }
        assertTrue(restarted.restore(original) is AuthState.Authenticated)
        provider.offline = false
        assertNotNull(auth.authorize()) // Back online: refreshed and usable.
        assertEquals(SessionValidity.VALID, auth.validity(session))
    }

    @Test fun anUncertainRefreshIsRetriedWithTheSameRefreshToken() = runTest {
        auth.signIn(signInA)
        val original = session
        afterAccessExpiry()
        provider.loseNextRefreshResponse = true // The server rotates, but the answer never arrives.
        assertTrue(auth.refreshValidity() is AuthState.Authenticated)
        assertEquals(original, session) // Nothing changed locally: the old pair is kept for the retry.
        assertEquals(1, saved.size) // Only the sign-in was stored; the lost pair was never seen.
        assertTrue(auth.refreshValidity() is AuthState.Authenticated)
        assertEquals(listOf(original.tokens.refreshToken, original.tokens.refreshToken), provider.refreshTokensPresented)
        assertNotEquals(original.tokens, session.tokens) // The retry obtained the active pair, without revoking the family.
        assertEquals(SessionValidity.VALID, auth.validity(session))
        assertEquals(1, provider.rotations(session))
    }

    @Test fun reusingAnOldRefreshTokenEndsTheSession() = runTest {
        auth.signIn(signInA)
        val stolen = session
        afterAccessExpiry()
        assertNotNull(auth.authorize()) // Rotated once.
        afterAccessExpiry()
        assertNotNull(auth.authorize()) // Rotated twice: the first token is now two steps old.
        val attacker = AuthManager(provider) { now }.apply { restore(stolen) }
        assertNull(attacker.authorize())
        assertEquals(ExpiryReason.REVOKED, (attacker.state as AuthState.SessionExpired).reason)
        assertEquals(ExpiryReason.REVOKED, (auth.refreshValidity() as AuthState.SessionExpired).reason) // The whole family.
    }

    @Test fun theNewPairIsPersistedBeforeItIsUsed() = runTest {
        auth.signIn(signInA)
        afterAccessExpiry()
        val authorized = auth.authorize()!!
        val transport = auth.bind(authorized) { token ->
            assertEquals(token, saved.last().tokens.accessToken) // Stored before this call could see it.
            Recorder().connect(token)
        }
        transport.pull(0, 10)
        assertEquals(session, saved.last())
    }

    @Test fun concurrentCallsShareASingleRefresh() = runTest {
        auth.signIn(signInA)
        val authorized = auth.authorize()!!
        afterAccessExpiry()
        provider.refreshYields = true
        val recorder = Recorder()
        val transport = auth.bind(authorized) { recorder.connect(it) }
        List(5) { async(start = CoroutineStart.UNDISPATCHED) { transport.pull(0, 10) } }.awaitAll()
        assertEquals(1, provider.refreshTokensPresented.size) // The others waited and used the new token.
        assertEquals(setOf(session.tokens.accessToken), recorder.tokens.toSet())
    }

    @Test fun a401IsRefreshedAndRetriedOnceAndASecondOneEndsTheSession() = runTest {
        auth.signIn(signInA)
        val before = session.tokens.accessToken
        val authorized = auth.authorize()!!
        val once = Recorder(unauthorizedCalls = 1)
        auth.bind(authorized) { once.connect(it) }.pull(0, 10)
        assertEquals(listOf(before, session.tokens.accessToken), once.tokens) // Retried with a fresh token.
        assertNotEquals(before, session.tokens.accessToken)
        val always = Recorder(unauthorizedCalls = 2)
        assertTrue(runCatching { auth.bind(authorized) { always.connect(it) }.pull(0, 10) }.exceptionOrNull() is SyncUnauthorizedException)
        assertTrue(auth.state is AuthState.SessionExpired)
    }

    @Test fun callsAreBoundedByATimeoutAndCancellable() = runTest {
        auth.signIn(signInA)
        val authorized = auth.authorize()!!
        val slow = object : SyncTransport {
            override val accountId = ACCOUNT_A.value
            override suspend fun push(deviceId: String, changes: List<PushRequest>): List<PushResult> = awaitCancellation()
            override suspend fun pull(since: Long, limit: Int): PullPage { delay(60_000); return PullPage(emptyList(), since, false) }
        }
        val bounded = auth.bind(authorized, slow, callTimeout = Duration.ofSeconds(30))
        val timeout = runCatching { bounded.pull(0, 10) }.exceptionOrNull()
        assertTrue(timeout is SyncTransportException && timeout !is SyncUnauthorizedException)
        assertTrue(auth.state is AuthState.Authenticated) // A timeout is a network problem, never an expiry.
        var cancelled = false
        val job = launch { try { bounded.push("dispositivo", emptyList()) } catch (e: CancellationException) { cancelled = true; throw e } }
        delay(1_000)
        job.cancel(); job.join()
        assertTrue(cancelled)
        assertTrue(auth.state is AuthState.Authenticated)
    }

    @Test fun revokedSessionsCannotSynchronizeAndNothingReachesTheServer() = runTest {
        val server = FakeSyncServer { LocalDate.parse("2026-12-01") }
        auth.signIn(signInA)
        val serverToken = server.signIn(ACCOUNT_A.value)
        val transport = auth.bind(auth.authorize()!!, server.transport(serverToken))
        val replica = SyncEngine.edit(Replica(ACCOUNT_A.value, "dispositivo"), SyncCodecs.dayKey(LocalDate.parse("2026-12-02")),
            SyncCodecs.encodeDay(DayRecord(com.turnocontrol.domain.PlannedDay(LocalDate.parse("2026-12-02"), com.turnocontrol.domain.DayKind.FREE, emptyList())))).replica
        // "Sign out everywhere": the server stops accepting this session's tokens and its refresh token.
        provider.revoke(session)
        server.revoke(serverToken)
        assertEquals(SyncStatus.AUTH_REQUIRED, SyncEngine.sync(replica, transport).status)
        assertTrue(server.received.isEmpty()) // Nothing reached the server.
        assertEquals(ExpiryReason.REVOKED, (auth.state as AuthState.SessionExpired).reason) // Learned from the refresh after the 401.
        // A transport bound to A always reports A as owner, so it cannot be used with B's data.
        auth.signOut(); auth.signIn(signInB)
        val forB = auth.bind(auth.authorize()!!, server.transport(server.signIn(ACCOUNT_B.value)))
        assertEquals(SyncStatus.ACCOUNT_MISMATCH, SyncEngine.sync(replica, forB).status)
        // Offline with an expired access token: a network error, not an expiry, and B stays signed in.
        afterAccessExpiry(); provider.offline = true
        val error = runCatching { forB.pull(0, 10) }.exceptionOrNull()
        assertTrue(error is SyncTransportException && error !is SyncUnauthorizedException)
        assertTrue(auth.state is AuthState.Authenticated)
        // After signing out, the old transport refuses to work.
        provider.offline = false; auth.signOut()
        assertTrue(runCatching { forB.pull(0, 10) }.exceptionOrNull() is SyncUnauthorizedException)
    }

    @Test fun identifiersAreValidatedAndSecretsNeverAppearInText() = runTest {
        listOf(null, "", "ana", "../../databases/turnocontrol", "00000000-0000-4000-8000-00000000000A", "00000000-0000-4000-8000-00000000000a/..",
            " 00000000-0000-4000-8000-00000000000a").forEach { assertNull(it, AccountId.parse(it)) }
        val session = (auth.signIn(signInA) as AuthState.Authenticated).session
        listOf(session.toString(), session.tokens.toString(), auth.state.toString()).forEach { text ->
            assertFalse(text, text.contains(session.tokens.accessToken) || text.contains(session.tokens.refreshToken) || text.contains("fake-"))
        }
        auth.signOut()
        auth.signIn(SignInRequest.Google("google-token-a", "nonce-secreto"))
        assertTrue(provider.seen.none { it.contains("clave-sintetica") || it.contains("google-token") || it.contains("nonce-secreto") })
    }
    // ---------- 0.4.0 §4.2: first or forgotten password with an e-mailed code

    @Test fun aCodeOpensASessionAndSetsTheFirstPassword() = runTest {
        assertEquals(AccountActionResult.Done, auth.requestCode(" ana@example.invalid "))
        assertEquals(listOf("ana@example.invalid"), provider.codesRequested)
        assertEquals(ACCOUNT_A, auth.signIn(SignInRequest.EmailCode("ana@example.invalid", "123456")).account())
        assertEquals(session, saved.last())
        val password = "nueva-clave-segura".toCharArray()
        assertEquals(AccountActionResult.Done, auth.changePassword(password))
        assertTrue("la contraseña se borra tras el intento", password.all { it == ' ' })
        auth.signOut()
        assertEquals(ACCOUNT_A, auth.signIn(email("ana@example.invalid", "nueva-clave-segura")).account())
        assertTrue(provider.seen.none { "123456" in it || "nueva-clave" in it })
    }

    @Test fun aWrongOrUnrequestedCodeChangesNothing() = runTest {
        auth.requestCode("ana@example.invalid")
        val wrong = auth.signIn(SignInRequest.EmailCode("ana@example.invalid", "000000"))
        assertEquals(AuthState.Failed(AuthError.InvalidCredentials, AuthState.Guest), wrong)
        assertEquals(AuthState.Guest, auth.signIn(SignInRequest.EmailCode("bea@example.invalid", "123456")).let { (it as AuthState.Failed).fallback })
        assertTrue(saved.isEmpty())
    }

    @Test fun aWeakPasswordIsRefusedAndTheOldOneStillWorks() = runTest {
        auth.signIn(signInA)
        assertEquals(AccountActionResult.Failed(AuthError.WeakPassword), auth.changePassword("corta".toCharArray()))
        auth.signOut()
        assertEquals(ACCOUNT_A, auth.signIn(signInA).account())
    }

    @Test fun anOldSessionNeedsTheReauthenticationCodeToChangeThePassword() = runTest {
        auth.signIn(signInA)
        now = now.plusSeconds(FakeAuthProvider.REAUTH_AFTER_SECONDS + 60) // Also expires the access token: refreshed first.
        assertEquals(AccountActionResult.Failed(AuthError.ReauthenticationNeeded), auth.changePassword("otra-clave-segura".toCharArray()))
        assertEquals(AccountActionResult.Done, auth.requestReauthentication())
        assertEquals(1, provider.reauthenticationsRequested)
        assertEquals(AccountActionResult.Done, auth.changePassword("otra-clave-segura".toCharArray(), nonce = provider.nonceCode))
        assertTrue(provider.rotations(session) >= 1)
    }

    @Test fun accountOperationsNeedAUsableSession() = runTest {
        assertEquals(AccountActionResult.Failed(AuthError.InvalidState), auth.changePassword("nueva-clave-segura".toCharArray()))
        auth.signIn(signInA)
        afterAccessExpiry(); provider.offline = true
        assertEquals(AccountActionResult.Failed(AuthError.Network), auth.requestReauthentication())
        assertTrue("sin conexión la sesión sigue", auth.state is AuthState.Authenticated)
        provider.offline = false; provider.expire(session)
        assertEquals(AccountActionResult.Failed(AuthError.Expired), auth.changePassword("nueva-clave-segura".toCharArray()))
        assertTrue(auth.state is AuthState.SessionExpired)
    }
}
