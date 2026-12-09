package com.turnocontrol.ui

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Found on the A53 (0.4.0 device test): "Tu cuenta tiene otra versión" stayed stale after a sync until a restart. */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarSyncInfoTest {
    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun aSynchronizationPassRefreshesWhatTheAccountHidesUnderSickLeave() {
        var hidden = emptySet<LocalDate>()
        val passes = MutableStateFlow(0L)
        val model = CalendarViewModel(flowOf(emptyList()), { emptyList() }, { _, _, _, _ -> }, { true to hidden }, passes)
        assertTrue(model.state.value.linked)
        assertTrue(model.state.value.accountHasOtherVersion.isEmpty())
        hidden = setOf(LocalDate.parse("2026-12-15")) // A pull parked a version; no calendar row changed.
        passes.value++
        assertEquals(setOf(LocalDate.parse("2026-12-15")), model.state.value.accountHasOtherVersion)
    }
}
