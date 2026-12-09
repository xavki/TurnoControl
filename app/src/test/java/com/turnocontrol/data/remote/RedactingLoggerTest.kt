package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.auth.SignInRequest
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** §6.2: the debug logger must never print credentials, tokens, e-mail addresses or auth bodies. */
class RedactingLoggerTest {
    private val server = MockWebServer().apply { start() }
    private val config = BackendConfig(server.url("/").toString(), "ANON-SECRETO")
    private val lines = mutableListOf<String>()
    private val http = BackendHttp.client { lines += it }
    @After fun stop() = server.shutdown()

    private val secrets = listOf("ANON-SECRETO", "ACCESS-SECRETO", "REFRESH-SECRETO", "CLAVE-SECRETA", "ana@example.invalid", "123456", "Bearer")

    @Test fun authCallsLogOnlyMethodPathAndStatus() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{"access_token":"ACCESS-SECRETO","refresh_token":"REFRESH-SECRETO","expires_in":900,"user":{"id":"11111111-2222-4333-8444-555555555555","email":"ana@example.invalid"}}"""))
        GoTrueAuthProvider(http, config).signIn(SignInRequest.Email("ana@example.invalid", "CLAVE-SECRETA".toCharArray()))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error_code":"otp_expired"}"""))
        GoTrueAuthProvider(http, config).signIn(SignInRequest.EmailCode("ana@example.invalid", "123456"))
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("POST /auth/v1/token -> 200"))
        lines.forEach { line -> secrets.forEach { assertFalse("$it en: $line", line.contains(it)) } }
    }

    @Test fun rpcBodiesAreLoggedWithTokenAndEmailFieldsRedacted() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"changes":[],"next_cursor":0,"has_more":false,"refresh_token":"REFRESH-SECRETO","email":"ana@example.invalid"}"""))
        RpcSyncTransport(http, config, "ACCESS-SECRETO", AccountId.parse("11111111-2222-4333-8444-555555555555")!!).pull(0, 10)
        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].contains("/rest/v1/rpc/sync_pull -> 200") && lines[0].contains("\"p_since\":0") && lines[0].contains("\"refresh_token\":\"***\""))
        secrets.forEach { assertFalse("$it en: ${lines[0]}", lines[0].contains(it)) }
    }

    @Test fun releaseClientsHaveNoLogger() {
        assertTrue(BackendHttp.client().interceptors.none { it is RedactingLogger })
        val c = BackendHttp.client()
        assertFalse(c.followRedirects); assertFalse(c.followSslRedirects); assertFalse(c.retryOnConnectionFailure); assertNull(c.cache)
        assertEquals(10_000, c.connectTimeoutMillis); assertEquals(20_000, c.readTimeoutMillis); assertEquals(30_000, c.callTimeoutMillis)
    }
}
