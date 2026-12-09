package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AccountId
import com.turnocontrol.domain.sync.ChangeOp
import com.turnocontrol.domain.sync.PullPage
import com.turnocontrol.domain.sync.PushRequest
import com.turnocontrol.domain.sync.PushResult
import com.turnocontrol.domain.sync.RecordKey
import com.turnocontrol.domain.sync.RemoteRecord
import com.turnocontrol.domain.sync.SyncEntity
import com.turnocontrol.domain.sync.SyncPayload
import com.turnocontrol.domain.sync.SyncTransportException
import com.turnocontrol.domain.sync.SyncUnauthorizedException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class RpcSyncTransportTest {
    private val server = MockWebServer().apply { start() }
    private val config = BackendConfig(server.url("/").toString(), "anon-key-sintetica")
    private val account = AccountId.parse("11111111-2222-4333-8444-555555555555")!!
    private val transport = RpcSyncTransport(BackendHttp.client(), config, "access-sintetico", account)
    @After fun stop() = server.shutdown()

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val day = RecordKey(SyncEntity.SCHEDULED_DAY, "2026-12-09")
    private val op1 = "aaaaaaaa-0000-4000-8000-000000000001"
    private val op2 = "aaaaaaaa-0000-4000-8000-000000000002"
    private val op3 = "aaaaaaaa-0000-4000-8000-000000000003"

    @Test fun pushSendsTheExactMutationShapeAndParsesEveryOutcome() = runTest {
        server.enqueue(json(200, """[
            {"operation_id":"$op1","status":"APPLIED","version":3,"seq":17},
            {"operation_id":"$op2","status":"CONFLICT","remote":{"key":"2026-12-09","entity":"SCHEDULED_DAY","version":4,"seq":18,"deleted":false,"data_format":1,"payload":"1|2026-12-09|FREE|MANUAL|","operation_id":"$op3"}},
            {"operation_id":"$op3","status":"REJECTED","reason":"tipo de día no admitido"}]"""))
        val results = transport.push("dddddddd-0000-4000-8000-000000000000", listOf(
            PushRequest(op1, day, ChangeOp.UPSERT, SyncPayload(SyncEntity.SCHEDULED_DAY, "1|2026-12-09|FREE|MANUAL|"), 2),
            PushRequest(op2, day, ChangeOp.DELETE, null, null),
            PushRequest(op3, day, ChangeOp.UPSERT, SyncPayload(SyncEntity.SCHEDULED_DAY, "x"), null),
        ))
        val request = server.takeRequest()
        assertEquals("/rest/v1/rpc/sync_push", request.path)
        assertEquals("Bearer access-sintetico", request.getHeader("Authorization"))
        assertEquals("anon-key-sintetica", request.getHeader("apikey"))
        assertEquals(
            """{"p_device_id":"dddddddd-0000-4000-8000-000000000000","p_mutations":[""" +
                """{"operation_id":"$op1","entity":"SCHEDULED_DAY","key":"2026-12-09","op":"UPSERT","payload":"1|2026-12-09|FREE|MANUAL|","base_version":2,"data_format":1},""" +
                """{"operation_id":"$op2","entity":"SCHEDULED_DAY","key":"2026-12-09","op":"DELETE","payload":null,"base_version":null,"data_format":1},""" +
                """{"operation_id":"$op3","entity":"SCHEDULED_DAY","key":"2026-12-09","op":"UPSERT","payload":"x","base_version":null,"data_format":1}]}""",
            request.body.readUtf8())
        assertEquals(listOf(
            PushResult.Applied(op1, 3, 17),
            PushResult.Conflict(op2, RemoteRecord(day, 4, 18, false, 1, SyncPayload(SyncEntity.SCHEDULED_DAY, "1|2026-12-09|FREE|MANUAL|"), op3)),
            PushResult.Rejected(op3, "tipo de día no admitido"),
        ), results)
    }

    @Test fun pullParsesPagesAndTombstones() = runTest {
        server.enqueue(json(200, """{"changes":[{"key":"2026-12-09","entity":"SCHEDULED_DAY","version":2,"seq":5,"deleted":true,"data_format":1,"payload":null,"operation_id":"$op1"}],"next_cursor":5,"has_more":true}"""))
        assertEquals(PullPage(listOf(RemoteRecord(day, 2, 5, true, 1, null, op1)), 5, true), transport.pull(4, 500))
        assertEquals("""{"p_since":4,"p_limit":500}""", server.takeRequest().body.readUtf8())
    }

    @Test fun authorizationFailuresAreUnauthorizedAndTheRestAreRetryableTransportErrors() = runTest {
        server.enqueue(json(401, """{"code":"PGRST303","message":"JWT expired"}"""))
        assertThrows(SyncUnauthorizedException::class.java) { kotlinx.coroutines.runBlocking { transport.pull(0, 10) } }
        server.enqueue(json(403, """{"code":"28000","message":"not authenticated"}"""))
        assertThrows(SyncUnauthorizedException::class.java) { kotlinx.coroutines.runBlocking { transport.pull(0, 10) } }
        for (response in listOf(json(400, """{"code":"22023"}"""), json(500, "{}"), json(200, """{"changes":"no"}"""),
                json(200, "no es json"), MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))) {
            server.enqueue(response)
            val e = assertThrows(SyncTransportException::class.java) { kotlinx.coroutines.runBlocking { transport.pull(0, 10) } }
            assertFalse(e is SyncUnauthorizedException)
        }
    }

    @Test fun aPushAnswerThatDoesNotMatchTheBatchIsRejectedWhole() = runTest {
        server.enqueue(json(200, """[{"operation_id":"$op2","status":"APPLIED","version":1,"seq":1}]"""))
        assertThrows(SyncTransportException::class.java) {
            kotlinx.coroutines.runBlocking { transport.push("dddddddd-0000-4000-8000-000000000000", listOf(PushRequest(op1, day, ChangeOp.DELETE, null, 1))) }
        }
    }

    @Test fun accountDeletionSendsTheConfirmationPhrase() = runTest {
        server.enqueue(json(200, """{"status":"DELETED","records":3,"history":1,"mutations":4}"""))
        assertEquals(AccountDeletion.DELETED, deleteMyAccount(BackendHttp.client(), config, "access-sintetico"))
        assertEquals("""{"p_confirmation":"ELIMINAR MI CUENTA"}""", server.takeRequest().body.readUtf8())
        server.enqueue(json(200, """{"status":"ALREADY_DELETED"}"""))
        assertEquals(AccountDeletion.ALREADY_DELETED, deleteMyAccount(BackendHttp.client(), config, "access-sintetico"))
        server.enqueue(json(403, """{"code":"28000","message":"recent authentication required"}"""))
        assertThrows(SyncUnauthorizedException::class.java) { kotlinx.coroutines.runBlocking { deleteMyAccount(BackendHttp.client(), config, "x") } }
    }
}
