package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DrivingEfficiencyAnalyzerTest {
    private fun sample(
        time: Long,
        odo: Double,
        soc: Double,
        online: Boolean = true,
        charging: Boolean = false,
        stockRange: Double? = null
    ) = TripHistorySample(time, odo, soc, online, charging, stockRange)

    @Test fun calculatesEfficiencyFromTheSameRollingSocWindow() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0),
            sample(31_000, 102.0, 79.0),
            sample(61_000, 105.0, 77.5)
        ))
        assertEquals(5.0, report.distanceKm, 0.0001)
        assertEquals(2.5, report.socConsumedPercent, 0.0001)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(50.0, report.socPer100Km!!, 0.0001)
        assertEquals(2, report.intervalCount)
    }

    @Test fun regenerationDoesNotReplaceAValidConsumptionObservation() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 70.0),
            sample(31_000, 102.0, 71.0),
            sample(61_000, 104.0, 69.0)
        ))
        assertEquals(2.0, report.distanceKm, 0.0001)
        assertEquals(2.0, report.socConsumedPercent, 0.0001)
        assertEquals(1.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(100.0, report.socPer100Km!!, 0.0001)
        assertEquals(1, report.intervalCount)
    }

    @Test fun aggregatesLastAndFirstOnlineSamplesAcrossTelemetryOutage() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0),
            sample(31_000, 101.0, 79.5, online = false),
            sample(260_000, 102.0, 79.0)
        ))
        assertEquals(2.0, report.distanceKm, 0.0001)
        assertEquals(1.0, report.socConsumedPercent, 0.0001)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(1, report.intervalCount)
    }

    @Test fun excludesChargingDetectedInsideTelemetryOutage() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0),
            sample(31_000, 101.0, 79.5, online = false, charging = true),
            sample(260_000, 102.0, 79.0),
            sample(290_000, 103.0, 78.5)
        ))
        assertEquals(1.0, report.distanceKm, 0.0001)
        assertEquals(0.5, report.socConsumedPercent, 0.0001)
        assertEquals(2.0, report.kmPerSocPercent!!, 0.0001)
        assertEquals(1, report.intervalCount)
    }

    @Test fun oneRealObservationReplacesOneOfEightOemSeedValues() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0, stockRange = 240.0),
            sample(31_000, 102.0, 79.0, stockRange = 237.0)
        ))
        val expectedRate = (7.0 * 3.0 + 2.0) / 8.0
        assertEquals(expectedRate, report.kmPerSocPercent!!, 0.0001)
        assertEquals(100.0 / expectedRate, report.socPer100Km!!, 0.0001)
    }

    @Test fun excludesChargingStationaryDrainAndImplausibleNormalJumps() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0),
            sample(31_000, 101.0, 79.5),
            sample(61_000, 102.0, 79.0, charging = true),
            sample(91_000, 103.0, 78.5),
            sample(121_000, 103.0, 77.5),
            sample(151_000, 110.0, 77.0)
        ))
        assertEquals(1.0, report.distanceKm, 0.0001)
        assertEquals(0.5, report.socConsumedPercent, 0.0001)
        assertEquals(1, report.intervalCount)
        assertEquals(3, report.excludedIntervalCount)
    }

    @Test fun noOemForecastOrValidDistanceProducesNoEfficiencyEstimate() {
        val report = DrivingEfficiencyAnalyzer.analyze(listOf(
            sample(1_000, 100.0, 80.0),
            sample(31_000, 100.0, 79.0)
        ))
        assertNull(report.socPer100Km)
        assertEquals(0, report.intervalCount)
    }
}
