package com.turnocontrol.domain.auth

import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.yield

/**
 * Deterministic in-memory identity service for tests. No network, no real accounts, synthetic ids only. Passwords are
 * kept as SHA-256 digests of synthetic values (never plaintext), compared and then discarded by the caller.
 *
 * Refresh tokens follow the GoTrue policy configured on the server (rotation, reuse interval 0;
 * backend/deploy/oracle/ACCOUNT_LIFECYCLE.md §1): presenting the active token rotates it; presenting the token right
 * before the active one (a lost response) returns the active pair again; presenting any older one is reuse and revokes
 * the whole session.
 */
class FakeAuthProvider(private val clock: () -> Instant) : AuthProvider {
    companion object {
        val ACCOUNT_A = AccountId.parse("00000000-0000-4000-8000-00000000000a")!!
        val ACCOUNT_B = AccountId.parse("00000000-0000-4000-8000-00000000000b")!!
        /** Access-token lifetime, as on the server (15 min). */
        const val SESSION_SECONDS = 900L
        /** GoTrue asks for the reauthentication nonce when the session is older than 24 h. */
        const val REAUTH_AFTER_SECONDS = 24 * 3600L
        fun digest(chars: CharArray) = MessageDigest.getInstance("SHA-256").digest(String(chars).toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private data class Account(val id: AccountId, val email: String, var passwordDigest: String, val googleToken: String)
    private val accounts = listOf(
        Account(ACCOUNT_A, "ana@example.invalid", digest("clave-sintetica-a".toCharArray()), "google-token-a"),
        Account(ACCOUNT_B, "bea@example.invalid", digest("clave-sintetica-b".toCharArray()), "google-token-b"),
    )
    /** One server session: its token chain (oldest first) and whether it still exists. */
    private class ServerSession(val identity: Identity, val id: String, val chain: MutableList<AuthSession>, var ended: ExpiryReason? = null)
    private val sessions = mutableListOf<ServerSession>()
    private var issued = 0
    var offline = false
    /** The next refresh is applied on the server but its response is lost (the caller sees Unreachable). */
    var loseNextRefreshResponse = false
    /** Suspends inside refresh, so concurrent callers can interleave in tests. */
    var refreshYields = false
    val signedOut = mutableListOf<AccountId>()
    /** Refresh tokens presented, in order. */
    val refreshTokensPresented = mutableListOf<String>()
    /** Every request seen, as its toString(): lets tests prove secrets never appear in text form. */
    val seen = mutableListOf<String>()
    /** E-mails that asked for a code (existing or not: the answer is the same). */
    val codesRequested = mutableListOf<String>()
    /** The code e-mailed to every account; a session older than [REAUTH_AFTER_SECONDS] needs [NONCE] to change the password. */
    var code = "123456"
    val nonceCode = "654321"
    var reauthenticationsRequested = 0
    private val sessionStart = mutableMapOf<String, Instant>()

    private fun issue(identity: Identity, sessionId: String): AuthSession {
        val n = ++issued
        return AuthSession(identity, SessionTokens("fake-access-$n", "fake-refresh-$n", sessionId), clock().plusSeconds(SESSION_SECONDS))
    }

    override suspend fun signIn(request: SignInRequest): AuthResult {
        seen += request.toString()
        if (offline) return AuthResult.Failure(AuthError.Network)
        val account = when (request) {
            is SignInRequest.Email -> accounts.firstOrNull { it.email == request.email && it.passwordDigest == digest(request.password) }
            is SignInRequest.Google -> if (request.rawNonce.isBlank()) null else accounts.firstOrNull { it.googleToken == request.idToken }
            is SignInRequest.EmailCode -> accounts.firstOrNull { it.email == request.email && request.code == code && request.email in codesRequested }
        } ?: return AuthResult.Failure(if (request is SignInRequest.Google && request.idToken == "cancelled") AuthError.Cancelled else AuthError.InvalidCredentials)
        val method = if (request is SignInRequest.Google) AuthMethod.GOOGLE else AuthMethod.EMAIL
        val identity = Identity(account.id, method, account.email.first() + "***@example.invalid")
        val id = "fake-session-id-${sessions.size + 1}"
        sessionStart[id] = clock()
        val first = issue(identity, id)
        sessions += ServerSession(identity, id, mutableListOf(first))
        return AuthResult.Success(first)
    }

    override suspend fun refresh(session: AuthSession): RefreshResult {
        if (refreshYields) yield()
        if (offline) return RefreshResult.Unreachable
        val presented = session.tokens.refreshToken
        refreshTokensPresented += presented
        val server = sessions.firstOrNull { s -> s.chain.any { it.tokens.refreshToken == presented } } ?: return RefreshResult.Rejected(ExpiryReason.REVOKED)
        server.ended?.let { return RefreshResult.Rejected(it) }
        val position = server.chain.indexOfFirst { it.tokens.refreshToken == presented }
        val result = when (position) {
            server.chain.lastIndex -> issue(server.identity, server.id).also { server.chain += it } // Rotation.
            server.chain.lastIndex - 1 -> server.chain.last() // Retry after a lost response: the active pair again.
            else -> { server.ended = ExpiryReason.REVOKED; return RefreshResult.Rejected(ExpiryReason.REVOKED) } // Reuse.
        }
        if (loseNextRefreshResponse) { loseNextRefreshResponse = false; return RefreshResult.Unreachable }
        return RefreshResult.Refreshed(result)
    }

    override suspend fun signOut(session: AuthSession) {
        signedOut += session.identity.accountId
        serverSession(session)?.ended = ExpiryReason.REVOKED
    }

    override suspend fun requestCode(email: String): AccountActionResult {
        if (offline) return AccountActionResult.Failed(AuthError.Network)
        codesRequested += email
        return AccountActionResult.Done
    }

    private fun sessionFor(accessToken: String) = sessions.firstOrNull { s -> s.ended == null && s.chain.last().tokens.accessToken == accessToken }

    override suspend fun updatePassword(accessToken: String, password: CharArray, nonce: String?): AccountActionResult {
        if (offline) return AccountActionResult.Failed(AuthError.Network)
        val server = sessionFor(accessToken) ?: return AccountActionResult.Failed(AuthError.Expired)
        if (password.size < 10) return AccountActionResult.Failed(AuthError.WeakPassword)
        val old = clock().isAfter(sessionStart.getValue(server.id).plusSeconds(REAUTH_AFTER_SECONDS))
        if (old && nonce != nonceCode) return AccountActionResult.Failed(AuthError.ReauthenticationNeeded)
        accounts.first { it.id == server.identity.accountId }.passwordDigest = digest(password)
        return AccountActionResult.Done
    }

    override suspend fun requestReauthentication(accessToken: String): AccountActionResult {
        if (offline) return AccountActionResult.Failed(AuthError.Network)
        sessionFor(accessToken) ?: return AccountActionResult.Failed(AuthError.Expired)
        reauthenticationsRequested++
        return AccountActionResult.Done
    }

    private fun serverSession(session: AuthSession) = sessions.firstOrNull { s -> s.chain.any { it.tokens == session.tokens } }

    /** Server-side revocation (e.g. "sign out everywhere" from another device). */
    fun revoke(session: AuthSession) { serverSession(session)?.ended = ExpiryReason.REVOKED }
    /** Server-side expiry (e.g. 90 days of inactivity). */
    fun expire(session: AuthSession) { serverSession(session)?.ended = ExpiryReason.EXPIRED }
    /** Number of rotations the server performed for [session]'s server session. */
    fun rotations(session: AuthSession) = (serverSession(session)?.chain?.size ?: 1) - 1
}
