package com.turnocontrol.domain.auth

import com.turnocontrol.domain.sync.PullPage
import com.turnocontrol.domain.sync.PushRequest
import com.turnocontrol.domain.sync.PushResult
import com.turnocontrol.domain.sync.SyncTransport
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Authentication domain (TurnoControl 0.3.0 phase 4B.1; session model reworked in 0.4.0 phase 1, see
 * docs/ARQUITECTURA_0.4.0.md §5). Pure Kotlin: no HTTP or Supabase dependency. The real provider (GoTrue behind the
 * gateway, e-mail and password) implements [AuthProvider] later; tests use an in-memory fake in test sources only.
 *
 * Invariants:
 *  - An account id is the server-issued user id (a UUID), never something the user typed; it is validated on entry.
 *  - Passwords are CharArrays, cleared after use, never stored, never part of toString(). Tokens never appear in toString().
 *  - Only the server can end a session: a rejected refresh token gives [AuthState.SessionExpired]. Time passing offline
 *    never does; an expired access token only means [SessionValidity.NEEDS_REFRESH].
 *  - Refreshes are serialized; a new token pair is persisted before it is used; after an uncertain refresh (timeout,
 *    lost response) the SAME refresh token is retried (backend/deploy/oracle/ACCOUNT_LIFECYCLE.md §1).
 */

/** Server-issued account identifier: a canonical lowercase UUID. Anything else is rejected. */
@JvmInline value class AccountId private constructor(val value: String) {
    override fun toString() = value
    companion object {
        private val uuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        fun parse(raw: String?): AccountId? = raw?.takeIf { uuid.matches(it) }?.let(::AccountId)
    }
}

enum class AuthMethod { GOOGLE, EMAIL }

/** Who is signed in. [maskedEmail] is for display only (e.g. "a***@e***.com"); it is never used for authorization. */
data class Identity(val accountId: AccountId, val method: AuthMethod, val maskedEmail: String)

/** The provider's token pair. [sessionId] is the server session (JWT `session_id` claim), or empty if unknown. Never printed. */
class SessionTokens(val accessToken: String, val refreshToken: String, val sessionId: String = "") {
    init { require(accessToken.isNotEmpty() && refreshToken.isNotEmpty()) { "Faltan los tokens de la sesión." } }
    override fun toString() = "SessionTokens(***)"
    override fun equals(other: Any?) = other is SessionTokens && other.accessToken == accessToken && other.refreshToken == refreshToken && other.sessionId == sessionId
    override fun hashCode() = 31 * (31 * accessToken.hashCode() + refreshToken.hashCode()) + sessionId.hashCode()
}

/** A provider session. [expiresAt] is the access token's expiry, not the session's: the server decides the latter. */
class AuthSession(val identity: Identity, val tokens: SessionTokens, val expiresAt: Instant) {
    override fun toString() = "AuthSession(identity=$identity, expiresAt=$expiresAt)"
    override fun equals(other: Any?) = other is AuthSession && other.identity == identity && other.tokens == tokens && other.expiresAt == expiresAt
    override fun hashCode() = 31 * (31 * identity.hashCode() + tokens.hashCode()) + expiresAt.hashCode()
}

sealed interface SignInRequest {
    /** Native Google sign-in (not offered in 0.4.0). The ID token is exchanged by the provider and never kept. */
    class Google(val idToken: String, val rawNonce: String) : SignInRequest { override fun toString() = "Google(***)" }
    /** The password is cleared by [AuthManager] after the attempt. */
    class Email(val email: String, val password: CharArray) : SignInRequest { override fun toString() = "Email(***)" }
    /**
     * The one-time code e-mailed by [AuthProvider.requestCode] (first password or forgotten password, 0.4.0 §4.2).
     * The session it opens is used right away to choose a password ([AuthManager.changePassword]).
     */
    class EmailCode(val email: String, val code: String) : SignInRequest { override fun toString() = "EmailCode(***)" }
}

sealed interface AuthError {
    data object Cancelled : AuthError
    data object InvalidCredentials : AuthError
    data object Network : AuthError
    data object Expired : AuthError
    data object Revoked : AuthError
    /** The operation is not valid in the current state (e.g. signing in while already signed in). */
    data object InvalidState : AuthError
    /** Too many attempts from this device or for this account: wait before retrying. */
    data object RateLimited : AuthError
    /** Changing the password of a session older than 24 h needs the e-mailed reauthentication code. */
    data object ReauthenticationNeeded : AuthError
    /** The server refused the new password (too short or too weak). */
    data object WeakPassword : AuthError
    data class Unknown(val code: String) : AuthError
}

sealed interface AuthResult {
    data class Success(val session: AuthSession) : AuthResult
    data class Failure(val error: AuthError) : AuthResult
}

/**
 * VALID and NEEDS_REFRESH are decided locally from the access token's expiry; EXPIRED and REVOKED only ever come from
 * the server rejecting the refresh token.
 */
enum class SessionValidity { VALID, NEEDS_REFRESH, EXPIRED, REVOKED }
enum class ExpiryReason { EXPIRED, REVOKED }

/** Outcome of exchanging the refresh token. */
sealed interface RefreshResult {
    data class Refreshed(val session: AuthSession) : RefreshResult
    /** The server refused the refresh token: inactivity or expiry, or revocation / reuse. The session is over. */
    data class Rejected(val reason: ExpiryReason) : RefreshResult
    /** No answer or an uncertain one (offline, timeout, lost response). Nothing changes; retry with the same token later. */
    data object Unreachable : RefreshResult
}

/** Outcome of an account operation that does not change who is signed in. */
sealed interface AccountActionResult {
    data object Done : AccountActionResult
    data class Failed(val error: AuthError) : AccountActionResult
}

/** Boundary to the real (GoTrue, data/remote) or fake (tests) identity service. */
interface AuthProvider {
    suspend fun signIn(request: SignInRequest): AuthResult
    /** Exchanges [session]'s refresh token. Must not throw for network problems: they are [RefreshResult.Unreachable]. */
    suspend fun refresh(session: AuthSession): RefreshResult
    /** Best effort and offline-safe: signing out locally never depends on the network. */
    suspend fun signOut(session: AuthSession)
    /** E-mails a one-time code. The answer never reveals whether the account exists. */
    suspend fun requestCode(email: String): AccountActionResult = AccountActionResult.Failed(AuthError.Unknown("not_supported"))
    /** [nonce] is the reauthentication code, needed only for sessions older than 24 h. Never keeps [password]. */
    suspend fun updatePassword(accessToken: String, password: CharArray, nonce: String?): AccountActionResult =
        AccountActionResult.Failed(AuthError.Unknown("not_supported"))
    /** E-mails the code that [updatePassword] needs as nonce. */
    suspend fun requestReauthentication(accessToken: String): AccountActionResult = AccountActionResult.Failed(AuthError.Unknown("not_supported"))
}

/** Where sessions are kept between launches (encrypted; see data/auth). Never consulted for authorization. */
interface SessionPersistence {
    fun save(session: AuthSession)
    fun clear(account: AccountId)
}

/** Explicit states: no Boolean combination can describe an impossible one. */
sealed interface AuthState {
    data object Guest : AuthState
    data class SigningIn(val method: AuthMethod, val previous: AuthState) : AuthState
    data class Authenticated(val session: AuthSession) : AuthState
    data class SwitchingAccount(val from: Identity, val method: AuthMethod) : AuthState
    /** The identity is known but cannot authorize anything until the same account signs in again. */
    data class SessionExpired(val identity: Identity, val reason: ExpiryReason) : AuthState
    /** A failed attempt; [fallback] is the state the app is still in (nothing changed). */
    data class Failed(val error: AuthError, val fallback: AuthState) : AuthState
}

/** An account that may synchronize right now. The token itself is fetched fresh for every call (see [AuthManager.bind]). */
class AuthorizedSession internal constructor(val accountId: AccountId)

/**
 * Authentication state machine. All transitions, refreshes included, are serialized by one lock; every one is explicit
 * and tested. Storage switching is coordinated by the caller (see data/accounts), never here.
 */
class AuthManager(
    private val provider: AuthProvider,
    private val persistence: SessionPersistence? = null,
    /** An access token this close to expiry is refreshed before use. */
    private val refreshMargin: Duration = Duration.ofSeconds(60),
    private val clock: () -> Instant = Instant::now,
) {
    private val lock = Mutex()
    @Volatile var state: AuthState = AuthState.Guest
        private set

    /** Settled state: a failure reports its error once and then leaves the app in its fallback state. */
    private val settled: AuthState get() = (state as? AuthState.Failed)?.fallback ?: state

    private fun method(request: SignInRequest) = when (request) {
        is SignInRequest.Google -> AuthMethod.GOOGLE
        is SignInRequest.Email, is SignInRequest.EmailCode -> AuthMethod.EMAIL
    }

    private suspend fun attempt(request: SignInRequest): AuthResult = try { provider.signIn(request) } finally {
        if (request is SignInRequest.Email) request.password.fill('\u0000')
    }

    /** Local check only: never EXPIRED or REVOKED (those need the server). */
    fun validity(session: AuthSession, now: Instant = clock()): SessionValidity =
        if (now.isBefore(session.expiresAt.minus(refreshMargin))) SessionValidity.VALID else SessionValidity.NEEDS_REFRESH

    /** From guest, after a failure, or to renew an expired session of the SAME account. */
    suspend fun signIn(request: SignInRequest): AuthState = lock.withLock {
        val current = settled
        if (current is AuthState.Authenticated) { (request as? SignInRequest.Email)?.password?.fill('\u0000'); return@withLock AuthState.Failed(AuthError.InvalidState, current).also { state = it } }
        state = AuthState.SigningIn(method(request), current)
        state = when (val result = attempt(request)) {
            is AuthResult.Failure -> AuthState.Failed(result.error, current)
            is AuthResult.Success -> {
                val expired = current as? AuthState.SessionExpired
                // Renewing an expired session must not silently become another account (that is a switch).
                if (expired != null && expired.identity.accountId != result.session.identity.accountId) {
                    provider.signOut(result.session)
                    AuthState.Failed(AuthError.InvalidState, current)
                } else AuthState.Authenticated(result.session).also { persistence?.save(result.session) }
            }
        }
        state
    }

    /** Signing out never needs the network and is idempotent; afterwards the app is a guest. */
    suspend fun signOut(): AuthState = lock.withLock {
        when (val current = settled) {
            is AuthState.Authenticated -> { runCatching { provider.signOut(current.session) }; persistence?.clear(current.session.identity.accountId) }
            is AuthState.SessionExpired -> persistence?.clear(current.identity.accountId)
            else -> Unit
        }
        state = AuthState.Guest
        state
    }

    /** Authenticated -> another account. On failure the original session stays as it was. */
    suspend fun switchAccount(request: SignInRequest): AuthState = lock.withLock {
        val current = settled as? AuthState.Authenticated
            ?: run { (request as? SignInRequest.Email)?.password?.fill('\u0000'); return@withLock AuthState.Failed(AuthError.InvalidState, settled).also { state = it } }
        state = AuthState.SwitchingAccount(current.session.identity, method(request))
        state = when (val result = attempt(request)) {
            is AuthResult.Failure -> AuthState.Failed(result.error, current)
            is AuthResult.Success -> {
                persistence?.save(result.session)
                if (result.session.identity.accountId != current.session.identity.accountId) {
                    runCatching { provider.signOut(current.session) }
                    persistence?.clear(current.session.identity.accountId)
                }
                AuthState.Authenticated(result.session)
            }
        }
        state
    }

    /**
     * Exchanges the refresh token now (app start, return to the foreground, before synchronizing). Offline or
     * uncertain: nothing changes and the session stays usable. Only a server rejection ends it.
     */
    suspend fun refreshValidity(): AuthState = lock.withLock {
        val current = settled as? AuthState.Authenticated ?: return@withLock state
        refreshLocked(current)
        state
    }

    /**
     * App start with a session read back from storage. Only from guest. No network: the session is restored as it was,
     * even if its access token already expired (it is refreshed before use). A revoked or expired session is detected
     * by the next refresh, never by the clock.
     */
    suspend fun restore(session: AuthSession): AuthState = lock.withLock {
        if (settled != AuthState.Guest) return@withLock state
        state = AuthState.Authenticated(session)
        state
    }

    /** The only way to obtain permission to synchronize. Null unless authenticated with a usable (or refreshable) session. */
    suspend fun authorize(): AuthorizedSession? = lock.withLock {
        val current = settled as? AuthState.Authenticated ?: return@withLock null
        val usable = if (validity(current.session) == SessionValidity.VALID) current.session else refreshLocked(current) ?: return@withLock null
        AuthorizedSession(usable.identity.accountId)
    }

    /**
     * One refresh, under [lock]. Returns the usable session, or null when the server is unreachable (state unchanged:
     * the old refresh token stays stored and is retried next time) or rejected the token (state: SessionExpired).
     */
    private suspend fun refreshLocked(current: AuthState.Authenticated): AuthSession? {
        val identity = current.session.identity
        return when (val result = provider.refresh(current.session)) {
            is RefreshResult.Refreshed -> {
                if (result.session.identity.accountId != identity.accountId) { // A refresh can never change the account.
                    expireLocked(identity, ExpiryReason.REVOKED); return null
                }
                persistence?.save(result.session) // Persisted before anyone can use the new pair.
                state = AuthState.Authenticated(result.session)
                result.session
            }
            is RefreshResult.Rejected -> { expireLocked(identity, result.reason); null }
            RefreshResult.Unreachable -> null
        }
    }

    private fun expireLocked(identity: Identity, reason: ExpiryReason) {
        state = AuthState.SessionExpired(identity, reason)
        if (reason == ExpiryReason.REVOKED) persistence?.clear(identity.accountId) // A revoked session is never kept.
    }

    /** The access token to send now for [account], refreshing first if needed. Throws instead of returning a stale token. */
    private suspend fun currentToken(account: AccountId, rejected: String? = null): String = lock.withLock {
        val current = settled as? AuthState.Authenticated
        if (current == null || current.session.identity.accountId != account) throw SyncUnauthorizedException()
        // Another caller may already have refreshed while this one waited for the lock: then its token is used.
        val stale = current.session.tokens.accessToken == rejected
        if (!stale && validity(current.session) == SessionValidity.VALID) return@withLock current.session.tokens.accessToken
        val refreshed = refreshLocked(current)
        when {
            refreshed != null -> refreshed.tokens.accessToken
            state is AuthState.SessionExpired -> throw SyncUnauthorizedException()
            else -> throw SyncTransportException("Sin conexión con el servidor.")
        }
    }

    /**
     * A fresh sign-in of the SAME account while authenticated (account deletion needs a sign-in of at most 10 minutes
     * ago). The new session replaces the current one; another account is refused and its session discarded.
     */
    suspend fun reauthenticate(request: SignInRequest): AuthResult = lock.withLock {
        val current = settled as? AuthState.Authenticated
            ?: run { (request as? SignInRequest.Email)?.password?.fill('\u0000'); return@withLock AuthResult.Failure(AuthError.InvalidState) }
        when (val result = attempt(request)) {
            is AuthResult.Failure -> result
            is AuthResult.Success -> if (result.session.identity.accountId != current.session.identity.accountId) {
                runCatching { provider.signOut(result.session) }
                AuthResult.Failure(AuthError.InvalidCredentials)
            } else {
                persistence?.save(result.session)
                state = AuthState.Authenticated(result.session)
                runCatching { provider.signOut(current.session) }
                result
            }
        }
    }

    /** Asks for the one-time code. Allowed in any state; it changes nothing locally. */
    suspend fun requestCode(email: String): AccountActionResult = provider.requestCode(email.trim())

    /**
     * Sets the signed-in account's password (right after [SignInRequest.EmailCode], or from Ajustes with the
     * reauthentication [nonce]). [password] is cleared afterwards, whatever the outcome.
     */
    suspend fun changePassword(password: CharArray, nonce: String? = null): AccountActionResult = try {
        withToken { provider.updatePassword(it, password, nonce) }
    } finally { password.fill('\u0000') }

    suspend fun requestReauthentication(): AccountActionResult = withToken { provider.requestReauthentication(it) }

    /**
     * Runs [block] with a usable access token of the signed-in account (refreshed first if needed). Signed out or
     * expired: [AuthError.InvalidState] / [AuthError.Expired]; server unreachable: [AuthError.Network].
     */
    suspend fun withToken(block: suspend (accessToken: String) -> AccountActionResult): AccountActionResult {
        val account = (settled as? AuthState.Authenticated)?.session?.identity?.accountId
            ?: return AccountActionResult.Failed(if (settled is AuthState.SessionExpired) AuthError.Expired else AuthError.InvalidState)
        val token = try { currentToken(account) } catch (e: SyncUnauthorizedException) {
            return AccountActionResult.Failed(AuthError.Expired)
        } catch (e: SyncTransportException) { return AccountActionResult.Failed(AuthError.Network) }
        return block(token)
    }

    private suspend fun expireAfterRepeatedRejection(account: AccountId) = lock.withLock {
        val current = settled as? AuthState.Authenticated ?: return@withLock
        if (current.session.identity.accountId == account) expireLocked(current.session.identity, ExpiryReason.EXPIRED)
    }

    /**
     * A transport for [authorized]'s account. Every call fetches the current access token (refreshing first if
     * needed) and builds the real transport with it through [connect]. A 401 triggers one refresh and one retry; a
     * second 401 ends the session. Each call is cancellable and bounded by [callTimeout].
     */
    fun bind(authorized: AuthorizedSession, callTimeout: Duration = Duration.ofSeconds(30), connect: (accessToken: String) -> SyncTransport): SyncTransport = object : SyncTransport {
        private val account = authorized.accountId

        private suspend fun <T> call(block: suspend (SyncTransport) -> T): T {
            val token = currentToken(account)
            return try { bounded { block(connect(token)) } } catch (e: SyncUnauthorizedException) {
                val renewed = currentToken(account, rejected = token)
                try { bounded { block(connect(renewed)) } } catch (again: SyncUnauthorizedException) { expireAfterRepeatedRejection(account); throw again }
            }
        }

        private suspend fun <T> bounded(block: suspend () -> T): T =
            withTimeoutOrNull(callTimeout.toMillis()) { block() } ?: throw SyncTransportException("El servidor no respondió a tiempo.")

        // The owner is the authenticated account, never an id taken from the request or the database.
        override val accountId: String get() {
            val current = (state as? AuthState.Failed)?.fallback ?: state
            if (current !is AuthState.Authenticated || current.session.identity.accountId != account) throw SyncUnauthorizedException()
            return account.value
        }
        override suspend fun push(deviceId: String, changes: List<PushRequest>): List<PushResult> = call { it.push(deviceId, changes) }
        override suspend fun pull(since: Long, limit: Int): PullPage = call { it.pull(since, limit) }
    }

    /** For transports that carry their own credentials (tests): the session checks still apply. */
    fun bind(authorized: AuthorizedSession, transport: SyncTransport, callTimeout: Duration = Duration.ofSeconds(30)): SyncTransport =
        bind(authorized, callTimeout) { transport }
}
