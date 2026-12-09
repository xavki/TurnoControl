package com.turnocontrol.data.remote

import com.turnocontrol.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

/*
 * Minimal HTTP client for the 0.4.0 backend (docs/ARQUITECTURA_0.4.0.md §6): OkHttp + kotlinx.serialization, only the
 * endpoints the gateway routes. Nothing here grants network access: the production manifest still removes INTERNET
 * (decision D4-2), so until that gate is opened every call fails as "no connection".
 *
 * Invariants:
 *  - No cache, no cookies, no redirects (a redirect could carry the token to another host).
 *  - Server texts are never shown to the user: callers map status and error_code to their own errors.
 *  - No logging in release. The debug logger never prints Authorization, apikey, the bodies of /token, /verify or
 *    /user, nor any *_token, password, nonce or e-mail field.
 */

/** Base URL and public anon key. Empty URL = no backend (release until the domain exists, decision D4-9). */
class BackendConfig(baseUrl: String, val anonKey: String) {
    val baseUrl: HttpUrl? = baseUrl.trim().trimEnd('/').takeIf { it.isNotEmpty() }?.toHttpUrlOrNull()
    val isConfigured get() = baseUrl != null && anonKey.isNotBlank()

    fun url(path: String): HttpUrl = requireNotNull(baseUrl) { "Sin servidor configurado." }.newBuilder()
        .encodedPath(path.substringBefore('?')).apply { path.substringAfter('?', "").takeIf { it.isNotEmpty() }?.let { encodedQuery(it) } }.build()

    override fun toString() = "BackendConfig(baseUrl=$baseUrl)"

    companion object {
        fun fromBuildConfig() = BackendConfig(BuildConfig.BACKEND_URL, BuildConfig.BACKEND_ANON_KEY)
    }
}

object BackendHttp {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val JSON_TYPE = "application/json".toMediaType()

    /** §6.2: connect 10 s, read 20 s, whole call 30 s. [debugLog] is only ever passed in debug builds. */
    fun client(debugLog: ((String) -> Unit)? = null): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .cache(null)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        // No hidden retries: the callers retry deliberately (same refresh token, idempotent operation ids).
        .retryOnConnectionFailure(false)
        .apply { if (debugLog != null) addInterceptor(RedactingLogger(debugLog)) }
        .build()

    fun body(element: JsonElement): RequestBody = json.encodeToString(JsonElement.serializer(), element).toRequestBody(JSON_TYPE)

    fun request(config: BackendConfig, path: String, accessToken: String? = null): Request.Builder = Request.Builder()
        .url(config.url(path))
        .header("apikey", config.anonKey)
        .header("Accept", "application/json")
        .apply { if (accessToken != null) header("Authorization", "Bearer $accessToken") }
}

/** A finished exchange: status and parsed JSON body (null when empty or not JSON). */
class HttpReply(val status: Int, val body: JsonElement?) {
    val ok get() = status in 200..299
    /** GoTrue's `error_code` (or PostgREST's `code`), for mapping only; never shown to the user. */
    val errorCode: String? get() = (body as? JsonObject)?.let { it.string("error_code") ?: it.string("code") ?: it.string("error") }
    override fun toString() = "HttpReply(status=$status)"
}

fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** Runs the call; cancelling the coroutine cancels it. Network failures are [IOException]s. */
suspend fun OkHttpClient.send(request: Request): HttpReply = suspendCancellableCoroutine { continuation ->
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            val reply = try {
                response.use { r ->
                    val text = r.body?.string().orEmpty()
                    HttpReply(r.code, text.takeIf { it.isNotBlank() }?.let { runCatching { BackendHttp.json.parseToJsonElement(it) }.getOrNull() })
                }
            } catch (e: IOException) { continuation.resumeWithException(e); return }
            continuation.resume(reply) // Ignored if the coroutine was cancelled meanwhile.
        }
    })
}

/**
 * Debug-only request log: method, path, status and duration, plus redacted bodies of the RPCs. Never headers.
 */
class RedactingLogger(private val sink: (String) -> Unit) : Interceptor {
    private companion object {
        val SECRET_BODIES = listOf("/auth/v1/token", "/auth/v1/verify", "/auth/v1/user", "/auth/v1/recover", "/auth/v1/reauthenticate", "/auth/v1/logout")
        val SECRET_FIELD = Regex("\"([A-Za-z_]*(token|password|nonce|email|apikey|secret)[A-Za-z_]*)\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\]]+)", RegexOption.IGNORE_CASE)
        fun redact(text: String) = SECRET_FIELD.replace(text) { "\"${it.groupValues[1]}\":\"***\"" }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        val secret = SECRET_BODIES.any { path.startsWith(it) }
        val started = System.nanoTime()
        val response = try { chain.proceed(request) } catch (e: IOException) {
            sink("${request.method} $path -> fallo de red (${e.javaClass.simpleName})"); throw e
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        if (secret) {
            sink("${request.method} $path -> ${response.code} (${ms} ms)")
        } else {
            val sent = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val received = response.peekBody(64 * 1024).string()
            sink("${request.method} $path -> ${response.code} (${ms} ms) enviado=${redact(sent)} recibido=${redact(received)}")
        }
        return response
    }
}

/** Display form of an e-mail address: "a***@e***.invalid". Never used for authorization. */
fun maskEmail(email: String): String {
    val at = email.lastIndexOf('@')
    if (at <= 0) return "***"
    val domain = email.substring(at + 1)
    val dot = domain.lastIndexOf('.')
    val host = if (dot > 0) domain.substring(0, dot) else domain
    val tld = if (dot > 0) domain.substring(dot) else ""
    return "${email.first()}***@${host.firstOrNull() ?: '*'}***$tld"
}

/** The `session_id` claim of a JWT, or "" (diagnostics only: the token is not verified here, the server does that). */
fun sessionIdOf(accessToken: String): String = runCatching {
    val payload = accessToken.split('.')[1]
    val bytes = java.util.Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '='))
    BackendHttp.json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject.string("session_id").orEmpty()
}.getOrDefault("")
