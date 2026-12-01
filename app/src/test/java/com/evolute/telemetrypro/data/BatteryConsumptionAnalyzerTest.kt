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
        charging: Boolean = false,
        stockRange: Double? = null
    ) = TripHistorySample(dayStart + minute * 60_000L, odo, soc, online, charging, stockRange)

    @Test fun usesRealSocChangesAnd52KwhCapacity() {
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

    @Test fun eachSubKilometreSocChangeIsOneRealObservation() {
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
        assertEquals(2, report.tripPoints.size)
    }

    @Test fun recoversOfflineGapFromLastAndFirstOnlineSamplesAsOneObservation() {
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

    @Test fun oneRealObservationReplacesOneOfEightOemSeedValuesInTilesAndGraph() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0, stockRange = 240.0),
                sample(2, 102.0, 79.0, stockRange = 237.0)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        val expected = 52.0 / ((7.0 * 3.0 + 2.0) / 8.0)
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(expected, report.todayKwhPer100Km!!, 0.0001)
        assertEquals(expected, report.tripPoints.single().consumptionKwhPer100Km, 0.0001)
    }

    @Test fun ninthActualObservationReplacesOldestValueInTilesAndLastGraphPoint() {
        val samples = buildList {
            add(sample(1, 100.0, 100.0, stockRange = 300.0))
            (1..8).forEach { n -> add(sample(1L + n, 100.0 + n * 2.0, 100.0 - n)) }
            add(sample(10, 120.0, 91.0))
        }
        val report = BatteryConsumptionAnalyzer.analyze(
            samples,
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )
        val expected = 52.0 / ((7.0 * 2.0 + 4.0) / 8.0)
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(expected, report.tripPoints.last().consumptionKwhPer100Km, 0.0001)
        assertEquals(9, report.tripPoints.size)
    }

    @Test fun startsSinceChargeAfterChargingBoundaryAndKeepsFollowingIntervals() {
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
        assertEquals(1, report.sinceChargePoints.size)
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

    @Test fun marksRecoveredGapOnGraphAndKeepsOneActualObservation() {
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

    @Test fun socIncreaseDoesNotReplaceAConsumptionObservation() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 79.5),
                sample(3, 102.0, 79.8)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(1.0, report.totalDistanceKm, 0.0001)
        assertEquals(1, report.tripPoints.size)
    }

    @Test fun restartsEfficiencyBaselineAfterOdometerRollback() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 90.0, 79.5),
                sample(3, 91.0, 79.0),
                sample(4, 92.0, 78.5)
            ),
            nowMs = dayStart + 10 * 60_000L,
            zoneId = zone
        )
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
    }

    @Test fun rejectsOdometerJumpDuringNormalPollingAndKeepsTrustedBaseline() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 106.0, 79.0),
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
