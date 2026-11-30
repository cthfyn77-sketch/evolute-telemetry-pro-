package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DailyMileageCalculatorTest {
    private fun sample(
        minute: Long,
        odometer: Double,
        timestamp: String,
        online: Boolean = true,
        charging: Boolean = false
    ) = DailyMileageCalculator.Sample(
        capturedAtMs = minute * 60_000L,
        vehicleUpdatedAt = timestamp,
        odometerKm = odometer,
        online = online,
        charging = charging
    )

    @Test
    fun sumsOnlyIntervalsBelongingToCurrentVehicleCalendarDay() {
        val samples = listOf(
            sample(0, 100.0, "2026-11-29T23:58:00+03:00"),
            sample(1, 101.0, "2026-11-29T23:59:00+03:00"),
            sample(2, 102.0, "2026-11-30T00:00:00+03:00"),
            sample(3, 102.5, "2026-11-30T00:01:00+03:00"),
            sample(4, 104.0, "2026-11-30T00:02:00+03:00")
        )
        assertEquals(2.0, DailyMileageCalculator.distanceTodayKm(samples)!!, 0.001)
    }

    @Test
    fun preservesExplicitVehicleTimestampOffsetWhenDeterminingDate() {
        val samples = listOf(
            sample(1, 50.0, "2026-11-30T23:59:00+03:00"),
            sample(2, 51.0, "2026-12-01T00:00:00+03:00"),
            sample(3, 52.0, "2026-12-01T00:01:00+03:00")
        )
        assertEquals(1.0, DailyMileageCalculator.distanceTodayKm(samples)!!, 0.001)
    }

    @Test
    fun supportsUtcAndUnixVehicleTimestamps() {
        assertEquals(
            java.time.LocalDate.of(2026, 11, 30),
            DailyMileageCalculator.vehicleDate("2026-11-30T23:30:00Z")
        )
        assertEquals(
            java.time.LocalDate.of(2026, 11, 30),
            DailyMileageCalculator.vehicleDate("1796074200")
        )
        assertEquals(
            java.time.LocalDate.of(2026, 11, 30),
            DailyMileageCalculator.vehicleDate("1796074200000")
        )
    }

    @Test
    fun excludesOfflineChargingLongGapAndImplausibleIntervals() {
        val samples = listOf(
            sample(0, 10.0, "2026-11-30T10:00:00Z"),
            sample(1, 11.0, "2026-11-30T10:01:00Z", online = false),
            sample(2, 12.0, "2026-11-30T10:02:00Z"),
            sample(3, 13.0, "2026-11-30T10:03:00Z", charging = true),
            sample(4, 14.0, "2026-11-30T10:04:00Z"),
            sample(7, 15.0, "2026-11-30T10:07:00Z"),
            sample(8, 25.0, "2026-11-30T10:08:00Z")
        )
        assertEquals(0.0, DailyMileageCalculator.distanceTodayKm(samples)!!, 0.001)
    }

    @Test
    fun doesNotUsePhoneClockWhenVehicleTimestampIsUnavailable() {
        assertNull(DailyMileageCalculator.distanceTodayKm(listOf(
            sample(1, 10.0, ""),
            sample(2, 11.0, null ?: "")
        )))
    }

    @Test
    fun returnsZeroForKnownVehicleDayWithoutMovement() {
        assertEquals(0.0, DailyMileageCalculator.distanceTodayKm(listOf(
            sample(1, 10.0, "2026-11-30T10:00:00Z"),
            sample(2, 10.0, "2026-11-30T10:01:00Z")
        ))!!, 0.001)
    }
}
