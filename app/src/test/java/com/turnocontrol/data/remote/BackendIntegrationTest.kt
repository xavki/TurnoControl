package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountActionResult
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.AuthSession
import com.turnocontrol.domain.auth.AuthState
import com.turnocontrol.domain.auth.ExpiryReason
import com.turnocontrol.domain.auth.RefreshResult
import com.turnocontrol.domain.auth.SessionTokens
import com.turnocontrol.domain.auth.SignInRequest
import com.turnocontrol.domain.sync.ChangeOp
import com.turnocontrol.domain.sync.PushRequest
import com.turnocontrol.domain.sync.PushResult
import com.turnocontrol.domain.sync.RecordKey
import com.turnocontrol.domain.sync.SyncEntity
import com.turnocontrol.domain.sync.SyncPayload
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The real client against the LOCAL Docker stack (GoTrue v2.198 + PostgREST + gateway), on the JVM: no Android network
 * permission involved (docs/ARQUITECTURA_0.4.0.md §6.4, phase 3). Skipped unless the stack is passed in; run it with
 * backend/deploy/oracle/tests/app-client-it.sh, which creates the synthetic accounts and sets their passwords.
 */
class BackendIntegrationTest {
    private fun prop(name: String): String? = System.getProperty("turnocontrol.it.$name")?.takeIf { it.isNotBlank() }
    private val base = prop("base")
    private val config by lazy { BackendConfig(base!!, prop("anonKey")!!) }
    private val http = BackendHttp.client()
    private val provider by lazy { GoTrueAuthProvider(http, config) }
    private val device = UUID.randomUUID().toString()

    @Before fun stackPresent() = assumeTrue("pila local no indicada (-Pturnocontrol.it.base)", base != null)

    private fun signIn(who: String): AuthSession = runBlocking {
        (provider.signIn(SignInRequest.Email(prop("${who}Email")!!, prop("${who}Password")!!.toCharArray())) as AuthResult.Success).session
    }
    private fun transport(session: AuthSession) = RpcSyncTransport(http, config, session.tokens.accessToken, session.identity.accountId)
    private fun day(date: String, state: String = "FREE") = SyncPayload(SyncEntity.SCHEDULED_DAY, "1|$date|$state|MANUAL|")
    private fun upsert(date: String, base: Long?, state: String = "FREE") =
        PushRequest(UUID.randomUUID().toString(), RecordKey(SyncEntity.SCHEDULED_DAY, date), ChangeOp.UPSERT, day(date, state), base)
    private fun freshDate() = "20${(30..89).random()}-0${(1..9).random()}-1${(0..9).random()}"

    @Test fun signInNeverRevealsWhichPartIsWrong() = runBlocking {
        val wrongPassword = provider.signIn(SignInRequest.Email(prop("aEmail")!!, "no-es-la-clave".toCharArray()))
        val noAccount = provider.signIn(SignInRequest.Email("nadie-${UUID.randomUUID()}@example.invalid", "no-es-la-clave".toCharArray()))
        assertEquals(AuthResult.Failure(AuthError.InvalidCredentials), wrongPassword)
        assertEquals(wrongPassword, noAccount)
        assertEquals(AccountActionResult.Done, provider.requestCode("nadie-${UUID.randomUUID()}@example.invalid"))
    }

    @Test fun refreshRotatesAndAReusedOldTokenRevokesTheSession() = runBlocking {
        val first = signIn("a")
        assertTrue(first.tokens.sessionId.isNotEmpty())
        val second = (provider.refresh(first) as RefreshResult.Refreshed).session
        assertNotEquals(first.tokens.refreshToken, second.tokens.refreshToken)
        assertEquals(first.identity.accountId, second.identity.accountId)
        // A lost response: retrying with the parent of the active token returns the active pair (ACCOUNT_LIFECYCLE.md §1).
        assertTrue(provider.refresh(first) is RefreshResult.Refreshed)
        val third = (provider.refresh(second) as RefreshResult.Refreshed).session
        // Presenting a grandparent is reuse: the whole session is revoked.
        assertEquals(RefreshResult.Rejected(ExpiryReason.REVOKED), provider.refresh(first))
        assertEquals(RefreshResult.Rejected(ExpiryReason.REVOKED), provider.refresh(third))
    }

    @Test fun signingOutOnOneDeviceKeepsTheOthersSignedIn() = runBlocking {
        val phone = signIn("b"); val tablet = signIn("b")
        provider.signOut(phone)
        assertEquals(RefreshResult.Rejected(ExpiryReason.REVOKED), provider.refresh(phone))
        assertTrue(provider.refresh(tablet) is RefreshResult.Refreshed)
    }

    @Test fun pushIsIdempotentConflictsAreReportedAndPullSeesTheResult() = runBlocking {
        val sync = transport(signIn("a"))
        val date = freshDate()
        val pullFrom = sync.pull(0, 1000).let { page -> var p = page; var c = p.nextCursor; while (p.hasMore) { p = sync.pull(c, 1000); c = p.nextCursor }; c }
        val first = upsert(date, null)
        val applied = sync.push(device, listOf(first)).single() as PushResult.Applied
        assertEquals(applied, sync.push(device, listOf(first)).single()) // Same operation id: same result, applied once.
        val stale = sync.push(device, listOf(upsert(date, null, "VACATION"))).single() as PushResult.Conflict
        assertEquals(day(date), stale.remote!!.payload)
        val rejected = sync.push(device, listOf(upsert(date, applied.version, "NOPE"))).single()
        assertTrue(rejected is PushResult.Rejected)
        val page = sync.pull(pullFrom, 1000)
        assertEquals(listOf(day(date)), page.changes.filter { it.key.key == date }.map { it.payload })
    }

    @Test fun anotherAccountNeverSeesTheData() = runBlocking {
        val date = freshDate()
        transport(signIn("a")).push(device, listOf(upsert(date, null)))
        var cursor = 0L; val keys = mutableListOf<String>()
        val b = transport(signIn("b"))
        do { val page = b.pull(cursor, 1000); keys += page.changes.map { it.key.key }; cursor = page.nextCursor } while (page.hasMore)
        assertFalse(date in keys)
    }

    @Test fun an401IsRefreshedOnceThroughTheAuthManager() = runBlocking {
        val real = signIn("a")
        // A session whose access token the server rejects but whose refresh token is good (as after a key rotation).
        val broken = AuthSession(real.identity, SessionTokens("not.a.valid-token", real.tokens.refreshToken, real.tokens.sessionId), real.expiresAt)
        val auth = AuthManager(provider)
        auth.restore(broken)
        val authorized = auth.authorize()!!
        val tokens = mutableListOf<String>()
        val bound = auth.bind(authorized) { token -> tokens += token; RpcSyncTransport(http, config, token, authorized.accountId) }
        bound.pull(0, 1)
        assertEquals(2, tokens.size)
        assertEquals("not.a.valid-token", tokens.first())
        assertTrue(auth.state is AuthState.Authenticated)
    }

    @Test fun invalidTokensAreUnauthorizedAndNoServerIsANetworkProblem() = runBlocking {
        val real = signIn("a")
        val forged = RpcSyncTransport(http, config, "eyJhbGciOiJIUzI1NiJ9.e30.forged", real.identity.accountId)
        assertThrows(SyncUnauthorizedException::class.java) { runBlocking { forged.pull(0, 1) } }
        val nowhere = BackendConfig("http://127.0.0.1:9", config.anonKey)
        assertEquals(AuthResult.Failure(AuthError.Network), GoTrueAuthProvider(http, nowhere).signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        assertEquals(RefreshResult.Unreachable, GoTrueAuthProvider(http, nowhere).refresh(real))
        val e = assertThrows(SyncTransportException::class.java) { runBlocking { RpcSyncTransport(http, nowhere, "t", real.identity.accountId).pull(0, 1) } }
        assertFalse(e is SyncUnauthorizedException)
    }

    @Test fun deletingTheAccountNeedsARecentSignInAndIsIdempotent() = runBlocking {
        assumeTrue("sin cuenta desechable", prop("cEmail") != null)
        val session = signIn("c")
        transport(session).push(device, listOf(upsert(freshDate(), null)))
        assertEquals(AccountDeletion.DELETED, deleteMyAccount(http, config, session.tokens.accessToken))
        assertEquals(AuthResult.Failure(AuthError.InvalidCredentials),
            provider.signIn(SignInRequest.Email(prop("cEmail")!!, prop("cPassword")!!.toCharArray())))
        assertEquals(RefreshResult.Rejected(ExpiryReason.REVOKED), provider.refresh(session))
    }
    /** §8.5 test 5 through the real stack: the server refuses a sick-leave day and stores nothing (migration 20261209). */
    @Test fun theServerRefusesSickLeave() = runBlocking {
        val sync = transport(signIn("a"))
        val date = freshDate()
        val raw = object : com.turnocontrol.domain.sync.SyncTransport by sync {}
        // The app cannot even build such a request (D4-1); bypass the guard with a raw RPC as a forged client would.
        val body = kotlinx.serialization.json.buildJsonObject {
            put("p_device_id", kotlinx.serialization.json.JsonPrimitive(device))
            put("p_mutations", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.buildJsonObject {
                put("operation_id", kotlinx.serialization.json.JsonPrimitive(UUID.randomUUID().toString()))
                put("entity", kotlinx.serialization.json.JsonPrimitive("SCHEDULED_DAY")); put("key", kotlinx.serialization.json.JsonPrimitive(date))
                put("op", kotlinx.serialization.json.JsonPrimitive("UPSERT")); put("payload", kotlinx.serialization.json.JsonPrimitive("1|$date|SICK_LEAVE|MANUAL|"))
                put("base_version", kotlinx.serialization.json.JsonNull); put("data_format", kotlinx.serialization.json.JsonPrimitive(1))
            }) })
        }
        val session = signIn("a")
        val reply = http.send(BackendHttp.request(config, "/rest/v1/rpc/sync_push", session.tokens.accessToken).post(BackendHttp.body(body)).build())
        assertEquals(200, reply.status)
        assertEquals("REJECTED", (reply.body as kotlinx.serialization.json.JsonArray)[0].let { (it as kotlinx.serialization.json.JsonObject).string("status") })
        var cursor = 0L; val keys = mutableListOf<String>()
        do { val page = raw.pull(cursor, 1000); keys += page.changes.map { it.key.key }; cursor = page.nextCursor } while (page.hasMore)
        assertFalse(date in keys)
    }
}
