package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountActionResult
import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.auth.AuthError
import com.turnocontrol.domain.auth.AuthMethod
import com.turnocontrol.domain.auth.AuthProvider
import com.turnocontrol.domain.auth.AuthResult
import com.turnocontrol.domain.auth.AuthSession
import com.turnocontrol.domain.auth.ExpiryReason
import com.turnocontrol.domain.auth.Identity
import com.turnocontrol.domain.auth.RefreshResult
import com.turnocontrol.domain.auth.SessionTokens
import com.turnocontrol.domain.auth.SignInRequest
import java.io.IOException
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * E-mail and password against GoTrue behind the gateway (docs/ARQUITECTURA_0.4.0.md §4–§5). Only the routed endpoints:
 * /token (password, refresh_token), /verify (recovery code), /recover, /user, /reauthenticate and /logout.
 *
 * Mapping rules (verified in the local stack, §4.2 and §5.4):
 *  - refresh: `session_expired` (inactivity) -> Rejected(EXPIRED); any other 4xx refusal of the refresh token (reused,
 *    revoked, unknown session) -> Rejected(REVOKED); no answer, 429 or 5xx -> Unreachable (retry with the SAME token).
 *  - sign-in errors never distinguish "no such account" from "wrong password".
 */
class GoTrueAuthProvider(
    private val http: OkHttpClient,
    private val config: BackendConfig,
    private val clock: () -> Instant = Instant::now,
) : AuthProvider {

    override suspend fun signIn(request: SignInRequest): AuthResult {
        if (!config.isConfigured) return AuthResult.Failure(AuthError.Unknown("provider_not_configured"))
        val (path, body) = when (request) {
            is SignInRequest.Email -> "/auth/v1/token?grant_type=password" to buildJsonObject {
                put("email", request.email.trim()); put("password", String(request.password))
            }
            is SignInRequest.EmailCode -> "/auth/v1/verify" to buildJsonObject {
                put("type", "recovery"); put("email", request.email.trim()); put("token", request.code.trim())
            }
            is SignInRequest.Google -> return AuthResult.Failure(AuthError.Unknown("google_not_supported")) // D4-3.
        }
        val reply = try { http.send(BackendHttp.request(config, path).post(BackendHttp.body(body)).build()) }
            catch (e: IOException) { return AuthResult.Failure(AuthError.Network) }
        return when {
            reply.ok -> session(reply)?.let { AuthResult.Success(it) } ?: AuthResult.Failure(AuthError.Unknown("invalid_session"))
            reply.status == 429 -> AuthResult.Failure(AuthError.RateLimited)
            reply.status in 400..499 -> AuthResult.Failure(AuthError.InvalidCredentials)
            else -> AuthResult.Failure(AuthError.Unknown("server_${reply.status}"))
        }
    }

    override suspend fun refresh(session: AuthSession): RefreshResult {
        if (!config.isConfigured) return RefreshResult.Unreachable
        val body = buildJsonObject { put("refresh_token", session.tokens.refreshToken) }
        val reply = try { http.send(BackendHttp.request(config, "/auth/v1/token?grant_type=refresh_token").post(BackendHttp.body(body)).build()) }
            catch (e: IOException) { return RefreshResult.Unreachable }
        return when {
            reply.ok -> session(reply)?.let { RefreshResult.Refreshed(it) } ?: RefreshResult.Unreachable
            reply.status == 429 || reply.status >= 500 -> RefreshResult.Unreachable
            reply.errorCode == "session_expired" -> RefreshResult.Rejected(ExpiryReason.EXPIRED)
            reply.status in 400..499 -> RefreshResult.Rejected(ExpiryReason.REVOKED)
            else -> RefreshResult.Unreachable
        }
    }

    override suspend fun signOut(session: AuthSession) {
        if (!config.isConfigured) return
        // scope=local: only THIS session. GoTrue's default (global) would also sign out the user's other devices.
        runCatching { http.send(BackendHttp.request(config, "/auth/v1/logout?scope=local", session.tokens.accessToken).post(BackendHttp.body(JsonObject(emptyMap()))).build()) }
    }

    override suspend fun requestCode(email: String): AccountActionResult =
        action { http.send(BackendHttp.request(config, "/auth/v1/recover").post(BackendHttp.body(buildJsonObject { put("email", email.trim()) })).build()) }

    override suspend fun updatePassword(accessToken: String, password: CharArray, nonce: String?): AccountActionResult = action {
        val body = buildJsonObject { put("password", String(password)); if (!nonce.isNullOrBlank()) put("nonce", nonce.trim()) }
        http.send(BackendHttp.request(config, "/auth/v1/user", accessToken).put(BackendHttp.body(body)).build())
    }

    override suspend fun requestReauthentication(accessToken: String): AccountActionResult =
        action { http.send(BackendHttp.request(config, "/auth/v1/reauthenticate", accessToken).get().build()) }

    private suspend fun action(call: suspend () -> HttpReply): AccountActionResult {
        if (!config.isConfigured) return AccountActionResult.Failed(AuthError.Unknown("provider_not_configured"))
        val reply = try { call() } catch (e: IOException) { return AccountActionResult.Failed(AuthError.Network) }
        return if (reply.ok) AccountActionResult.Done else AccountActionResult.Failed(when {
            reply.status == 429 -> AuthError.RateLimited
            reply.errorCode == "reauthentication_needed" -> AuthError.ReauthenticationNeeded
            reply.errorCode == "weak_password" || reply.errorCode == "same_password" -> AuthError.WeakPassword
            reply.errorCode == "reauthentication_not_valid" -> AuthError.InvalidCredentials
            reply.status == 401 || reply.status == 403 -> AuthError.Expired
            else -> AuthError.Unknown("server_${reply.status}")
        })
    }

    /** A GoTrue session response, or null if it is not one (never trusted partially). */
    private fun session(reply: HttpReply): AuthSession? = runCatching {
        val o = reply.body!!.jsonObject
        val user = o["user"]!!.jsonObject
        val account = AccountId.parse(user.string("id")!!) ?: return null
        val access = o.string("access_token")!!
        val expiresAt = o["expires_at"]?.jsonPrimitive?.longOrNull?.let(Instant::ofEpochSecond)
            ?: clock().plusSeconds(o["expires_in"]!!.jsonPrimitive.longOrNull!!)
        AuthSession(
            Identity(account, AuthMethod.EMAIL, maskEmail(user.string("email").orEmpty())),
            SessionTokens(access, o.string("refresh_token")!!, sessionIdOf(access)),
            expiresAt,
        )
    }.getOrNull()
}
