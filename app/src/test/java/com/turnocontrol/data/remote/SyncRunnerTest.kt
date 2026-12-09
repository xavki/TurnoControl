package com.turnocontrol.data.remote

import com.turnocontrol.domain.auth.AuthManager
import com.turnocontrol.domain.auth.FakeAuthProvider
import com.turnocontrol.domain.auth.SignInRequest
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncRunnerTest {
    private val now = Instant.parse("2026-12-09T10:00:00Z")
    private val manager = AuthManager(FakeAuthProvider { now }) { now }
    private fun unusedStore(): com.turnocontrol.data.SyncStore = throw AssertionError("no debe llegar a la base de datos")

    @Test fun withoutABackendNothingIsAttempted() = runTest {
        manager.signIn(SignInRequest.Email("ana@example.invalid", "clave-sintetica-a".toCharArray()))
        val runner = SyncRunner(manager, BackendConfig("", ""), BackendHttp.client(), ::unusedStore)
        assertEquals(SyncRun.NotConfigured, runner.run())
        assertNull(runner.transport())
    }

    @Test fun aGuestNeverSynchronizes() = runTest {
        val runner = SyncRunner(manager, BackendConfig("http://127.0.0.1:9", "anon"), BackendHttp.client(), ::unusedStore)
        assertEquals(SyncRun.NotAuthorized, runner.run())
    }

    @Test fun burstsOfEditsBecomeOnePass() = runTest {
        val runs = mutableListOf<SyncRun>()
        val runner = SyncRunner(manager, BackendConfig("", ""), BackendHttp.client(), ::unusedStore)
        val scheduler = ForegroundSyncScheduler(this, runner, debounceMillis = 1_000, onFinished = { runs += it })
        repeat(5) { scheduler.onLocalChange(); advanceTimeBy(500) }
        assertTrue(runs.isEmpty())
        advanceTimeBy(1_001); runCurrent()
        assertEquals(listOf<SyncRun>(SyncRun.NotConfigured), runs)
        scheduler.onForeground(); runCurrent()
        assertEquals(2, runs.size)
    }

    /** Found on a cold start in the device test: the stored session must be restored before the first pass. */
    @Test fun theStartUpPassWaitsForTheSessionToBeRestored() = runTest {
        val order = mutableListOf<String>()
        val runner = SyncRunner(manager, BackendConfig("", ""), BackendHttp.client(), ::unusedStore)
        val scheduler = ForegroundSyncScheduler(this, runner, onFinished = { order += "sync" }, beforeRun = { order += "restore" })
        scheduler.onForeground(); runCurrent()
        assertEquals(listOf("restore", "sync"), order)
    }
}
