package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DrivingEfficiencyAnalyzerTest {
    private fun sample(time: Long, odo: Double, soc: Double, online: Boolean = true,
        charging: Boolean = false) = TripHistorySample(time * 3L, odo, soc, online, charging, null)

    @Test fun startsWithDefaultAndGraduallyReplacesItWithThreeSocEvents() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 102.0, 79.0),
            sample(61_000, 104.0, 78.0), sample(91_000, 108.0, 76.0)
        ))
        assertEquals(8.0, report.distanceKm, 0.0001)
        assertEquals(4.0, report.socConsumedPercent, 0.0001)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(50.0, report.socPer100Km!!, 0.0001)
        assertEquals(3, report.intervalCount)
    }

    @Test fun socRiseWithoutDistanceKeepsEarlierObservations() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 102.0, 79.0),
            sample(61_000, 102.0, 80.0), sample(91_000, 104.0, 79.0),
            sample(121_000, 106.0, 78.0)
        ))
        assertEquals(6.0, report.distanceKm, 0.0001)
        assertEquals(3, report.intervalCount)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
    }

    @Test fun socRiseWithDistanceExcludesOnlyThatInterval() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 102.0, 79.0),
            sample(61_000, 104.0, 80.0), sample(91_000, 106.0, 79.0),
            sample(121_000, 108.0, 78.0)
        ))
        assertEquals(6.0, report.distanceKm, 0.0001)
        assertEquals(3, report.intervalCount)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
    }

    @Test fun multiPercentSocDropIsOneFullObservation() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 104.0, 78.0)
        ))
        assertEquals(4.0, report.distanceKm, 0.0001)
        assertEquals(2.0, report.socConsumedPercent, 0.0001)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(1, report.intervalCount)
    }

    @Test fun excludesTelemetryGapAndResetsBaselineAfterReconnect() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 101.0, 80.0, online = false),
            sample(260_000, 102.0, 79.0), sample(290_000, 104.0, 78.0)
        ))
        assertEquals(2.0, report.distanceKm, 0.0001)
        assertEquals(1, report.intervalCount)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
    }

    @Test fun excludesChargingAndUsesFreshBaselineAfterCableRemoval() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0), sample(31_000, 100.0, 80.0, charging = true),
            sample(61_000, 100.0, 90.0, charging = true), sample(91_000, 100.0, 90.0),
            sample(121_000, 102.0, 89.0)
        ))
        assertEquals(2.0, report.distanceKm, 0.0001)
        assertEquals(1, report.intervalCount)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
    }
}
