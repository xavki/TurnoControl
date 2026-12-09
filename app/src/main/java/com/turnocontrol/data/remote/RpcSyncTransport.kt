package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.sync.PullPage
import com.turnocontrol.domain.sync.PushRequest
import com.turnocontrol.domain.sync.PushResult
import com.turnocontrol.domain.sync.RecordKey
import com.turnocontrol.domain.sync.RemoteRecord
import com.turnocontrol.domain.sync.SyncEntity
import com.turnocontrol.domain.sync.SyncPayload
import com.turnocontrol.domain.sync.SyncTransport
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * `public.sync_push` / `public.sync_pull` through the gateway (backend/supabase/migrations/20261122000000_turno_sync.sql).
 * Built by [com.turnocontrol.domain.auth.AuthManager.bind] for ONE access token; the account is the session's, never
 * sent in a request (the server takes it from the verified JWT).
 *
 * Errors: 401, or 403 with SQLSTATE 28000 (not authenticated / account gone) -> [SyncUnauthorizedException];
 * anything else, including no answer -> [SyncTransportException] (the engine retries; operations are idempotent).
 * A response that does not match the protocol is a transport error too, never partially applied.
 */
class RpcSyncTransport(
    private val http: OkHttpClient,
    private val config: BackendConfig,
    private val accessToken: String,
    account: AccountId,
) : SyncTransport {
    override val accountId: String = account.value

    override suspend fun push(deviceId: String, changes: List<PushRequest>): List<PushResult> {
        val reply = rpc(http, config, accessToken, "sync_push", buildJsonObject {
            put("p_device_id", deviceId)
            put("p_mutations", buildJsonArray { changes.forEach { add(mutation(it)) } })
        })
        return parse { reply.jsonArray.map(::pushResult) }.also { results ->
            if (results.map { it.operationId } != changes.map { it.operationId }) throw SyncTransportException("Respuesta del servidor no válida.")
        }
    }

    override suspend fun pull(since: Long, limit: Int): PullPage {
        val reply = rpc(http, config, accessToken, "sync_pull", buildJsonObject { put("p_since", since); put("p_limit", limit) })
        return parse {
            val o = reply.jsonObject
            PullPage(o["changes"]!!.jsonArray.map { remote(it.jsonObject) }, o.long("next_cursor"), o["has_more"]!!.jsonPrimitive.booleanOrNull!!)
        }
    }

    private fun mutation(change: PushRequest): JsonObject = buildJsonObject {
        put("operation_id", change.operationId)
        put("entity", change.key.entity.name)
        put("key", change.key.key)
        put("op", change.op.name)
        put("payload", change.payload?.text?.let(::JsonPrimitive) ?: JsonNull)
        put("base_version", change.baseVersion?.let(::JsonPrimitive) ?: JsonNull)
        put("data_format", change.dataFormat)
    }

    private fun pushResult(element: JsonElement): PushResult {
        val o = element.jsonObject
        val id = o.string("operation_id")!!
        return when (o.string("status")) {
            "APPLIED" -> PushResult.Applied(id, o.long("version"), o.long("seq"))
            "CONFLICT" -> PushResult.Conflict(id, (o["remote"] as? JsonObject)?.let(::remote))
            "REJECTED" -> PushResult.Rejected(id, o.string("reason").orEmpty())
            else -> throw IllegalArgumentException("status")
        }
    }

    private fun remote(o: JsonObject): RemoteRecord {
        val entity = SyncEntity.valueOf(o.string("entity")!!)
        val deleted = o["deleted"]!!.jsonPrimitive.booleanOrNull!!
        return RemoteRecord(
            key = RecordKey(entity, o.string("key")!!), version = o.long("version"), seq = o.long("seq"), deleted = deleted,
            dataFormat = o.long("data_format").toInt(), payload = o.string("payload")?.let { SyncPayload(entity, it) },
            operationId = o.string("operation_id")!!,
        )
    }
}

/** Outcome of `public.delete_my_account` (backend/supabase/migrations/20261125000000_account_deletion.sql). */
enum class AccountDeletion { DELETED, ALREADY_DELETED }

/** The confirmation phrase the server requires, exactly. */
const val DELETE_ACCOUNT_CONFIRMATION = "ELIMINAR MI CUENTA"

/**
 * Deletes the signed-in account on the server. The server demands a sign-in of at most 10 minutes ago (`amr`): the app
 * asks for the password again right before calling this. 401/403 -> [SyncUnauthorizedException] (sign in again).
 */
suspend fun deleteMyAccount(http: OkHttpClient, config: BackendConfig, accessToken: String): AccountDeletion {
    val reply = rpc(http, config, accessToken, "delete_my_account", buildJsonObject { put("p_confirmation", DELETE_ACCOUNT_CONFIRMATION) })
    return parse { AccountDeletion.valueOf(reply.jsonObject.string("status")!!) }
}

private suspend fun rpc(http: OkHttpClient, config: BackendConfig, accessToken: String, name: String, args: JsonObject): JsonElement {
    if (!config.isConfigured) throw SyncTransportException("Sin servidor configurado.")
    val reply = try {
        http.send(BackendHttp.request(config, "/rest/v1/rpc/$name", accessToken).post(BackendHttp.body(args)).build())
    } catch (e: IOException) { throw SyncTransportException("Sin conexión con el servidor.") }
    return when {
        reply.ok -> reply.body ?: throw SyncTransportException("Respuesta del servidor no válida.")
        reply.status == 401 || (reply.status == 403 && reply.errorCode == "28000") -> throw SyncUnauthorizedException()
        else -> throw SyncTransportException("El servidor no pudo completar la operación (${reply.status}).")
    }
}

private inline fun <T> parse(block: () -> T): T = try { block() } catch (e: SyncTransportException) { throw e } catch (e: RuntimeException) {
    throw SyncTransportException("Respuesta del servidor no válida.")
}

private fun JsonObject.long(name: String): Long = this[name]!!.jsonPrimitive.longOrNull!!
