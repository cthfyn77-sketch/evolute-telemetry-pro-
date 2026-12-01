package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BatteryConsumptionAnalyzerTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val dayStart = LocalDate.of(2026, 12, 1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun sample(
        minute: Long,
        odo: Double,
        soc: Double,
        online: Boolean = true,
        charging: Boolean = false
    ) = TripHistorySample(dayStart + minute * 60_000L, odo, soc, online, charging)

    @Test fun computesConsumptionUsing52KwhNominalCapacity() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0)),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(26.0, report.todayKwhPer100Km!!, 0.0001)
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(1, report.tripPoints.size)
    }

    @Test fun excludesOfflineAndLongGapIntervals() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 79.5, online = false),
                sample(10, 102.0, 79.0)
            ),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        assertNull(report.averageKwhPer100Km)
        assertTrue(report.tripPoints.isEmpty())
    }

    @Test fun startsSinceChargeCalculationAfterLatestChargingSample() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 70.0),
                sample(2, 101.0, 69.0),
                sample(3, 101.0, 80.0, charging = true),
                sample(4, 102.0, 79.0),
                sample(5, 104.0, 78.0)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(17.333333, report.sinceChargeKwhPer100Km!!, 0.001)
        assertEquals(3.0, report.sinceChargeDistanceKm!!, 0.0001)
        assertEquals(1, report.sinceChargePoints.size)
    }

    @Test fun marksGraphBreakAfterInvalidInterval() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 79.5),
                sample(10, 102.0, 79.0),
                sample(11, 103.0, 78.5)
            ),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        assertEquals(2, report.tripPoints.size)
        assertTrue(report.tripPoints[1].gapBefore)
        assertFalse(report.tripPoints[0].gapBefore)
    }
}
