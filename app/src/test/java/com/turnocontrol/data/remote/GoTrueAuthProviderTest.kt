package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountActionResult
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.ExpiryReason
import com.turnocontrol.domain.auth.RefreshResult
import com.turnocontrol.domain.auth.SignInRequest
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class GoTrueAuthProviderTest {
    private val server = MockWebServer().apply { start() }
    private val config = BackendConfig(server.url("/").toString(), "anon-key-sintetica")
    private val now = Instant.parse("2026-12-09T10:00:00Z")
    private val provider = GoTrueAuthProvider(BackendHttp.client(), config) { now }
    @After fun stop() = server.shutdown()

    private val accountId = "11111111-2222-4333-8444-555555555555"
    private fun jwt(sessionId: String) = "h." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"session_id":"$sessionId"}""".toByteArray()) + ".s"
    private fun sessionJson(access: String = jwt("ses-1"), refresh: String = "refresh-1", id: String = accountId) =
        """{"access_token":"$access","token_type":"bearer","expires_in":900,"expires_at":${now.epochSecond + 900},"refresh_token":"$refresh","user":{"id":"$id","email":"ana@example.invalid"}}"""
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun signedIn() = (kotlinx.coroutines.runBlocking {
        server.enqueue(json(200, sessionJson())); provider.signIn(SignInRequest.Email("ana@example.invalid", "clave".toCharArray()))
    } as AuthResult.Success).session.also { server.takeRequest() }

    @Test fun passwordSignInSendsOnlyWhatGoTrueNeedsAndParsesTheSession() = runTest {
        server.enqueue(json(200, sessionJson()))
        val result = provider.signIn(SignInRequest.Email(" ana@example.invalid ", "clave-sintetica".toCharArray())) as AuthResult.Success
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/auth/v1/token?grant_type=password", request.path)
        assertEquals("anon-key-sintetica", request.getHeader("apikey"))
        assertNull(request.getHeader("Authorization"))
        val body = BackendHttp.json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(setOf("email", "password"), body.keys)
        assertEquals("ana@example.invalid", body.string("email"))
        with(result.session) {
            assertEquals(accountId, identity.accountId.value)
            assertEquals("a***@e***.invalid", identity.maskedEmail)
            assertEquals("refresh-1", tokens.refreshToken)
            assertEquals("ses-1", tokens.sessionId)
            assertEquals(now.plusSeconds(900), expiresAt)
        }
    }

    @Test fun theCodeIsVerifiedAsARecovery() = runTest {
        server.enqueue(json(200, sessionJson()))
        assertTrue(provider.signIn(SignInRequest.EmailCode("ana@example.invalid", " 123456 ")) is AuthResult.Success)
        val request = server.takeRequest()
        assertEquals("/auth/v1/verify", request.path)
        assertEquals("""{"type":"recovery","email":"ana@example.invalid","token":"123456"}""", request.body.readUtf8())
    }

    @Test fun signInFailuresNeverRevealWhetherTheAccountExists() = runTest {
        for (body in listOf("""{"error_code":"invalid_credentials"}""", """{"error_code":"email_not_confirmed"}""", """{"error_code":"otp_expired"}""")) {
            server.enqueue(json(400, body))
            assertEquals(AuthResult.Failure(AuthError.InvalidCredentials), provider.signIn(SignInRequest.Email("x@example.invalid", "c".toCharArray())))
        }
        server.enqueue(json(429, """{"error_code":"over_request_rate_limit"}"""))
        assertEquals(AuthResult.Failure(AuthError.RateLimited), provider.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        server.enqueue(json(500, "{}"))
        assertEquals(AuthResult.Failure(AuthError.Unknown("server_500")), provider.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertEquals(AuthResult.Failure(AuthError.Network), provider.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        server.enqueue(json(200, sessionJson(id = "not-a-uuid")))
        assertEquals(AuthResult.Failure(AuthError.Unknown("invalid_session")), provider.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        assertEquals(AuthResult.Failure(AuthError.Unknown("google_not_supported")), provider.signIn(SignInRequest.Google("t", "n")))
    }

    @Test fun refreshOnlyEndsTheSessionWhenTheServerRefusesTheToken() = runTest {
        val session = signedIn()
        server.enqueue(json(200, sessionJson(refresh = "refresh-2")))
        val refreshed = provider.refresh(session) as RefreshResult.Refreshed
        assertEquals("refresh-2", refreshed.session.tokens.refreshToken)
        val request = server.takeRequest()
        assertEquals("/auth/v1/token?grant_type=refresh_token", request.path)
        assertEquals("""{"refresh_token":"refresh-1"}""", request.body.readUtf8())

        server.enqueue(json(400, """{"code":400,"error_code":"session_expired","msg":"Session Expired (Inactivity)"}"""))
        assertEquals(RefreshResult.Rejected(ExpiryReason.EXPIRED), provider.refresh(session))
        for (code in listOf("refresh_token_already_used", "refresh_token_not_found", "session_not_found")) {
            server.enqueue(json(400, """{"error_code":"$code"}"""))
            assertEquals(code, RefreshResult.Rejected(ExpiryReason.REVOKED), provider.refresh(session))
        }
        for (response in listOf(json(500, "{}"), json(503, ""), json(429, "{}"), MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))) {
            server.enqueue(response)
            assertEquals(RefreshResult.Unreachable, provider.refresh(session))
        }
    }

    @Test fun accountActionsMapGoTrueErrors() = runTest {
        server.enqueue(json(200, "{}"))
        assertEquals(AccountActionResult.Done, provider.requestCode(" ana@example.invalid "))
        assertEquals("""{"email":"ana@example.invalid"}""", server.takeRequest().body.readUtf8())

        server.enqueue(json(400, """{"error_code":"reauthentication_needed"}"""))
        assertEquals(AccountActionResult.Failed(AuthError.ReauthenticationNeeded), provider.updatePassword("at", "nueva-clave".toCharArray(), null))
        assertEquals("""{"password":"nueva-clave"}""", server.takeRequest().body.readUtf8())
        server.enqueue(json(200, "{}"))
        assertEquals(AccountActionResult.Done, provider.updatePassword("at", "nueva-clave".toCharArray(), "654321"))
        server.takeRequest().let {
            assertEquals("PUT", it.method); assertEquals("Bearer at", it.getHeader("Authorization"))
            assertEquals("""{"password":"nueva-clave","nonce":"654321"}""", it.body.readUtf8())
        }
        server.enqueue(json(422, """{"error_code":"weak_password"}"""))
        assertEquals(AccountActionResult.Failed(AuthError.WeakPassword), provider.updatePassword("at", "corta".toCharArray(), null))
        server.enqueue(json(401, "{}"))
        assertEquals(AccountActionResult.Failed(AuthError.Expired), provider.requestReauthentication("at"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertEquals(AccountActionResult.Failed(AuthError.Network), provider.requestReauthentication("at"))
    }

    @Test fun signingOutEndsOnlyThisSession() = runTest {
        val session = signedIn()
        server.enqueue(MockResponse().setResponseCode(204))
        provider.signOut(session)
        val request = server.takeRequest()
        assertEquals("/auth/v1/logout?scope=local", request.path)
        assertEquals("Bearer ${session.tokens.accessToken}", request.getHeader("Authorization"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        provider.signOut(session) // Offline: never throws.
    }

    @Test fun redirectsAreNeverFollowed() = runTest {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://evil.example.invalid/steal"))
        assertEquals(AuthResult.Failure(AuthError.Unknown("server_302")), provider.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        assertEquals(1, server.requestCount)
    }

    @Test fun withoutABackendNothingIsSent() = runTest {
        val offline = GoTrueAuthProvider(BackendHttp.client(), BackendConfig("", ""))
        assertEquals(AuthResult.Failure(AuthError.Unknown("provider_not_configured")), offline.signIn(SignInRequest.EmailCode("x@example.invalid", "1")))
        assertEquals(RefreshResult.Unreachable, offline.refresh(signedIn()))
        assertEquals(AccountActionResult.Failed(AuthError.Unknown("provider_not_configured")), offline.requestCode("x@example.invalid"))
        assertEquals(0, server.requestCount - 1) // Only signedIn() reached the server.
    }
}
