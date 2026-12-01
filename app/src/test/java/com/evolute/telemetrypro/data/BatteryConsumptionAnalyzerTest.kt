package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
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

    @Test fun computesConsumptionUsing52KwhNominalCapacityAndKilometreCheckpoints() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0)),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(26.0, report.todayKwhPer100Km!!, 0.0001)
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(2, report.tripPoints.size)
    }


    @Test fun interpolatesSubKilometreSamplesAtOneKilometreCheckpoints() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 100.5, 79.75),
                sample(3, 101.0, 79.5)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(1.0, report.totalDistanceKm, 0.0001)
        assertEquals(1, report.tripPoints.size)
    }

    @Test fun recoversOfflineAndLongGapDistanceFromLastOnlineSamples() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 79.5, online = false),
                sample(10, 102.0, 79.0)
            ),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(1, report.tripPoints.size)
        assertTrue(report.tripPoints.single().gapBefore)
    }

    @Test fun recoversLargeSocDropAcrossRealTelemetryGap() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 70.0), sample(10, 112.0, 58.0)),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        assertEquals(52.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(12.0, report.totalDistanceKm, 0.0001)
        assertEquals(12.0, report.tripPoints.single().distanceKm, 0.0001)
        assertTrue(report.tripPoints.single().gapBefore)
    }

    @Test fun startsSinceChargeAfterChargingBoundaryAndKeepsFollowingKilometres() {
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
        assertEquals(26.0, report.sinceChargeKwhPer100Km!!, 0.001)
        assertEquals(2.0, report.sinceChargeDistanceKm!!, 0.0001)
        assertEquals(2, report.sinceChargePoints.size)
    }

    @Test fun recognizesStationarySocIncreaseAsChargeWithoutChargingFlag() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 70.0),
                sample(2, 100.0, 80.0),
                sample(3, 101.0, 79.5),
                sample(4, 102.0, 79.0)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.sinceChargeKwhPer100Km!!, 0.001)
        assertEquals(2.0, report.sinceChargeDistanceKm!!, 0.0001)
    }

    @Test fun marksRecoveredGapOnGraphWithoutDroppingRecoveredConsumption() {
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
        assertEquals(3, report.tripPoints.size)
        assertTrue(report.tripPoints[1].gapBefore)
        assertEquals(3.0, report.totalDistanceKm, 0.0001)
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
    }

    @Test fun rejectsImplausibleNormalSocJumpButAcceptsItAcrossGap() {
        val normal = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 101.0, 50.0)),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertNull(normal.averageKwhPer100Km)
        assertEquals(0.0, normal.totalDistanceKm, 0.0)

        val recovered = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(10, 101.0, 50.0)),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        assertEquals(1560.0, recovered.averageKwhPer100Km!!, 0.0001)
        assertEquals(1.0, recovered.totalDistanceKm, 0.0001)
    }

    @Test fun includesRegenerationAsNegativeNetConsumption() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 79.5),
                sample(3, 102.0, 79.8)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(5.2, report.averageKwhPer100Km!!, 0.0001)
    }


    @Test fun ignoresOneOffOdometerRollbackWithoutCountingNegativeDistance() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 90.0, 79.5),
                sample(3, 101.0, 79.5),
                sample(4, 102.0, 79.0)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
    }

    @Test fun rejectsOdometerJumpOverFiveKmWithinThreeMinutesAndKeepsTrustedBaseline() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                // Implausible 6 km jump in one minute must be ignored.
                sample(2, 106.0, 79.0),
                // Continue from the last trusted sample at 100 km.
                sample(3, 101.0, 79.5),
                sample(4, 102.0, 79.0)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(2, report.tripPoints.size)
    }

    @Test fun parkedSocDropIsNotCountedAsDrivingConsumption() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 100.0, 79.0),
                sample(3, 101.0, 78.5)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(1.0, report.totalDistanceKm, 0.0001)
    }
}
