package com.turnocontrol.domain.sync

import com.turnocontrol.domain.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class SyncCodecsTest {
    private val date = LocalDate.parse("2026-12-31")
    private val key = SyncCodecs.dayKey(date)

    @Test fun dayRoundTripIsCanonicalAndOrderIndependent() {
        val late = ProvisionalInterval(LocalTime.of(22, 0), LocalTime.of(2, 0), 0, 1, isExtra = true)
        val early = ProvisionalInterval(LocalTime.of(8, 0), LocalTime.of(12, 0), 0, 0)
        val a = SyncCodecs.encodeDay(DayRecord(PlannedDay(date, DayKind.WORK, listOf(late, early)), "OCR_REVIEWED")) as LocalRecord.Shared
        val b = SyncCodecs.encodeDay(DayRecord(PlannedDay(date, DayKind.WORK, listOf(early, late)), "OCR_REVIEWED")) as LocalRecord.Shared
        assertEquals(a, b)
        assertEquals("1|2026-12-31|WORK|OCR_REVIEWED|08:00+0-12:00+0:N,22:00+0-02:00+1:E", a.payload.text)
        val decoded = SyncCodecs.decodeDay(key, a.payload)
        assertEquals(listOf(early, late), decoded.day.intervals)
        assertEquals("OCR_REVIEWED", decoded.origin)
    }

    @Test fun sharedStatesRoundTripSickLeaveStaysLocalAndUnknownIsNeverStored() {
        SyncCodecs.shareableDayKinds.forEach { kind ->
            val intervals = if (kind == DayKind.WORK) listOf(ProvisionalInterval(LocalTime.of(8, 0), LocalTime.of(9, 0), 0, 0)) else emptyList()
            val encoded = SyncCodecs.encodeDay(DayRecord(PlannedDay(date, kind, intervals)))
            assertTrue(encoded is LocalRecord.Shared)
            assertEquals(kind, SyncCodecs.decodeDay(key, encoded.payload).day.kind)
        }
        // D4-1: every persisted state except sick leave is synchronized.
        assertEquals(DataFormat.persistedDayKinds - DayKind.SICK_LEAVE, SyncCodecs.shareableDayKinds)
        val sick = SyncCodecs.encodeDay(DayRecord(PlannedDay(date, DayKind.SICK_LEAVE, emptyList()), "OCR_REVIEWED"))
        assertEquals(LocalRecord.LocalOnly(SyncPayload(SyncEntity.SCHEDULED_DAY, "1|2026-12-31|SICK_LEAVE|OCR_REVIEWED|")), sick)
        assertEquals(DayKind.SICK_LEAVE, SyncCodecs.localDay(key, sick).day.kind)
        assertThrows(SyncFormatException::class.java) { SyncCodecs.decodeDay(key, sick.payload) } // Never as a synchronized day.
        assertEquals(sick, SyncCodecs.localRecord(key, sick.payload.text))
        assertTrue(SyncCodecs.localRecord(key, "1|2026-12-31|FREE|MANUAL|") is LocalRecord.Shared)
        assertThrows(SyncFormatException::class.java) { SyncCodecs.localDay(key, LocalRecord.LocalOnly(SyncPayload(SyncEntity.SCHEDULED_DAY, "1|2026-12-31|FREE|MANUAL|"))) }
        assertThrows(IllegalArgumentException::class.java) { SyncCodecs.encodeDay(DayRecord(PlannedDay(date, DayKind.SICK_LEAVE, listOf(ProvisionalInterval(LocalTime.of(8, 0), LocalTime.of(9, 0), 0, 0))))) }
        assertThrows(IllegalArgumentException::class.java) { SyncCodecs.encodeDay(DayRecord(PlannedDay(date, DayKind.UNKNOWN, emptyList()))) }
    }

    @Test fun nonCanonicalMismatchedOrMalformedPayloadsAreRefused() {
        fun refused(text: String, k: RecordKey = key) = SyncCodecs.validationError(k, SyncPayload(SyncEntity.SCHEDULED_DAY, text)) != null
        assertTrue(refused("1|2026-12-31|WORK|MANUAL|8:00+0-12:00+0:N"))
        assertTrue(refused("1|2026-12-31|WORK|MANUAL|12:00+0-13:00+0:N,08:00+0-09:00+0:N")) // Unsorted.
        assertTrue(refused("1|2026-12-31|LIBRE|MANUAL|"))
        assertTrue(refused("1|2026-12-31|FREE|OCR|"))
        assertTrue(refused("1|2026-12-31|FREE|MANUAL|", SyncCodecs.dayKey(date.plusDays(1))))
        assertTrue(refused("1|2026-12-31|WORK|MANUAL|25:00+0-26:00+0:N"))
        assertFalse(refused("1|2026-12-31|FREE|MANUAL|"))
        assertNotNull(SyncCodecs.validationError(key, SyncPayload(SyncEntity.SCHEDULED_DAY, "1|2026-12-31|FREE|MANUAL|"), dataFormat = 2))
    }

    @Test fun ratesAndPayslipsUseNaturalKeysAndStrictAmounts() {
        val rate = SyncCodecs.encodeRate(RateRecord("NIGHT", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-06-30"), BigDecimal("1.2500")))
        assertEquals("1|NIGHT|2026-01-01|2026-06-30|1.25|EUR", rate.payload.text)
        assertEquals(BigDecimal("1.25"), SyncCodecs.decodeRate(SyncCodecs.rateKey("NIGHT", LocalDate.parse("2026-01-01")), rate.payload).amount)
        assertThrows(IllegalArgumentException::class.java) { SyncCodecs.encodeRate(RateRecord("BONUS", LocalDate.parse("2026-01-01"), null, BigDecimal.ONE)) }
        assertThrows(IllegalArgumentException::class.java) { SyncCodecs.encodeRate(RateRecord("NIGHT", LocalDate.parse("2026-02-01"), LocalDate.parse("2026-01-01"), BigDecimal.ONE)) }
        val slip = SyncCodecs.encodePayslip(PayslipRecord(YearMonth.of(2026, 2), null, BigDecimal("1234.50")))
        assertEquals("1|2026-02|-|1234.5", slip.payload.text)
        assertThrows(IllegalArgumentException::class.java) { SyncCodecs.encodePayslip(PayslipRecord(YearMonth.of(2026, 2), null, null)) }
    }

    @Test fun profileAndContractEscapeSeparatorsAndStayStrict() {
        val profile = ProfileRecord("Ana | 100% turno", "A|B", "Europe/Madrid")
        val encoded = SyncCodecs.encodeProfile(profile)
        assertEquals("1|Ana %7C 100%25 turno|A%7CB|Europe/Madrid", encoded.payload.text)
        assertEquals(profile, SyncCodecs.decodeProfile(SyncCodecs.profileKey, encoded.payload))
        assertNotNull(SyncCodecs.validationError(SyncCodecs.profileKey, SyncPayload(SyncEntity.PROFILE, "1|Ana|%41|UTC")))
        assertNotNull(SyncCodecs.validationError(SyncCodecs.profileKey, SyncPayload(SyncEntity.PROFILE, "1|Ana||UTC|extra")))
        assertNotNull(SyncCodecs.validationError(SyncCodecs.profileKey, SyncPayload(SyncEntity.PROFILE, "1|Ana||Mars/Olympus")))
        val contract = SyncCodecs.encodeContract(ContractRecord("FULL", 2400, "WEEK", LocalDate.parse("2026-01-01"), null))
        assertEquals("1|FULL|2400|WEEK|2026-01-01|-", contract.payload.text)
        assertNotNull(SyncCodecs.validationError(SyncCodecs.contractKey, SyncPayload(SyncEntity.CONTRACT, "1|FULL|0|WEEK|2026-01-01|-")))
    }

    @Test fun overlappingRatePeriodsAreInvalidAcrossRecords() {
        val open = SyncCodecs.encodeRate(RateRecord("HOURLY_BASE", LocalDate.parse("2026-01-01"), null, BigDecimal.TEN))
        val later = SyncCodecs.encodeRate(RateRecord("HOURLY_BASE", LocalDate.parse("2026-04-01"), null, BigDecimal("11")))
        val closed = SyncCodecs.encodeRate(RateRecord("HOURLY_BASE", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-03-31"), BigDecimal.TEN))
        val k1 = SyncCodecs.rateKey("HOURLY_BASE", LocalDate.parse("2026-01-01")); val k2 = SyncCodecs.rateKey("HOURLY_BASE", LocalDate.parse("2026-04-01"))
        assertNotNull(SyncRules.validate(mapOf(k1 to open, k2 to later)))
        assertNull(SyncRules.validate(mapOf(k1 to closed, k2 to later)))
    }
}
