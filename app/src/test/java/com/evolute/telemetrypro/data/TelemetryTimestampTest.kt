package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class TelemetryTimestampTest {
    @Test fun parsesIsoTimestampWithVehicleOffset() {
        val parsed = TelemetryTimestamp.parse("2026-11-30T09:29:13+03:00")!!
        assertEquals(Instant.parse("2026-11-30T06:29:13Z").toEpochMilli(), parsed.epochMillis)
        assertEquals("+03:00", parsed.zoneId)
    }

    @Test fun preservesFloatingVehicleWallClockWithoutPhoneZone() {
        val parsed = TelemetryTimestamp.parse("2026-11-30 09:29:13")!!
        assertEquals(Instant.parse("2026-11-30T09:29:13Z").toEpochMilli(), parsed.epochMillis)
        assertEquals("Z", parsed.zoneId)
    }

    @Test fun parsesUnixSecondsAndMilliseconds() {
        assertEquals(1_800_000_000_000L, TelemetryTimestamp.parse("1800000000")!!.epochMillis)
        assertEquals(1_800_000_000_000L, TelemetryTimestamp.parse("1800000000000")!!.epochMillis)
    }

    @Test fun invalidTimestampDoesNotInventAnInstant() {
        assertNull(TelemetryTimestamp.parse("30.11 09:29:13"))
    }
}
