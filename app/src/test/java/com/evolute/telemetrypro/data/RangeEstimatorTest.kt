package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    private fun sample(soc: Double, odo: Double, minute: Int, charging: Boolean = false,
        online: Boolean = true, updatedAt: String? = null) =
        RangeEstimator.Sample(odo, soc, minute * 120_000L + 1L, charging, online, updatedAt)

    @Test fun cachedAnalysisIsInvalidatedWhenANewSampleArrives() {
        val estimator = RangeEstimator()
        val initial = estimator.estimate(80.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(280.0, initial.rangeKm, 0.0001)

        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        val updated = estimator.estimate(79.0, null, sessionStartedAtMillis = 0L)!!
        val blendedKmPerSoc = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(79.0 * blendedKmPerSoc, updated.rangeKm, 0.0001)
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, updated.source)
    }

    @Test fun startsWithAgreedDefaultOfThreePointFiveKmPerSocPercent() {
        val result = RangeEstimator().estimate(80.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.DEFAULT_BASELINE, result.source)
        assertEquals(280.0, result.rangeKm, 0.0001)
        assertEquals(100.0 / 3.5, result.socPer100Km, 0.0001)
        assertEquals(0.0, result.distanceWindowKm, 0.0)
    }

    @Test fun eachValidSocEventGraduallyReplacesOneDefaultValue() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        val result = estimator.estimate(79.0, 237.0, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(79.0 * rate, result.rangeKm, 0.0001)
        assertEquals(100.0 / rate, result.socPer100Km, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun threeLatestValidSocEventsReplaceAllDefaults() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        estimator.add(sample(78.0, 104.0, 2))
        estimator.add(sample(76.0, 108.0, 3))
        val result = estimator.estimate(76.0, 228.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_SOC_EFFICIENCY, result.source)
        assertEquals(152.0, result.rangeKm, 0.0001)
        assertEquals(50.0, result.socPer100Km, 0.0001)
        assertEquals(8.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun fourthObservationReplacesOldestOfThree() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        estimator.add(sample(78.0, 104.0, 2))
        estimator.add(sample(77.0, 106.0, 3))
        estimator.add(sample(76.0, 110.0, 4))
        val result = estimator.estimate(76.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (2.0 + 2.0 + 4.0) / 3.0
        assertEquals(76.0 * rate, result.rangeKm, 0.0001)
        assertEquals(8.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun socRiseWithoutOdometerChangeMovesBaselineButPreservesPreviousMeasurements() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        estimator.add(sample(80.0, 102.0, 2))
        estimator.add(sample(79.0, 104.0, 3))
        estimator.add(sample(78.0, 106.0, 4))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.0, result.rangeKm / 78.0, 0.0001)
        assertEquals(6.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun socRiseWithOdometerIncreaseExcludesThatIntervalOnly() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 102.0, 1))
        estimator.add(sample(80.0, 104.0, 2))
        estimator.add(sample(79.0, 106.0, 3))
        estimator.add(sample(78.0, 108.0, 4))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        val rate = 2.0
        assertEquals(78.0 * rate, result.rangeKm, 0.0001)
        assertEquals(6.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun multiPercentSocChangeUsesFullDeltaAsOneObservation() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(78.0, 104.0, 1))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(78.0 * rate, result.rangeKm, 0.0001)
        assertEquals(4.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun parkedSocDropIsNotRoadConsumptionAndStartsNewBaseline() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 100.0, 1))
        estimator.add(sample(78.0, 102.0, 2))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(78.0 * rate, result.rangeKm, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun telemetryGapWithFlatOrFallingSocKeepsFullDistanceAndResetsBaseline() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(80.0, 101.0, 1, online = false))
        estimator.add(sample(79.0, 102.0, 10))
        estimator.add(sample(78.0, 104.0, 11))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(78.0 * 2.5, result.rangeKm, 0.0001)
        assertEquals(4.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun chargingAndCableRemovalDoNotContaminateNextDrivingMeasurement() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(80.0, 100.0, 1, charging = true))
        estimator.add(sample(90.0, 100.0, 2, charging = true))
        estimator.add(sample(90.0, 100.0, 3))
        estimator.add(sample(89.0, 102.0, 4))
        val result = estimator.estimate(89.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(89.0 * rate, result.rangeKm, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun odometerRollbackResetsBaselineWithoutNegativeDistance() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(79.0, 99.0, 1))
        estimator.add(sample(78.0, 101.0, 2))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 3.5 + 2.0) / 3.0
        assertEquals(78.0 * rate, result.rangeKm, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test fun repeatedVehicleUpdateTimestampIsIgnored() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(79.0, 101.0, 0, updatedAt = "2026-12-01T10:00:00Z")
            .copy(capturedAtMillis = 60_001L))
        estimator.add(sample(79.0, 101.0, 1, updatedAt = "2026-12-01T10:01:00Z"))
        estimator.add(sample(78.0, 102.0, 2, updatedAt = "2026-12-01T10:02:00Z"))
        val result = estimator.estimate(78.0, null, sessionStartedAtMillis = 0L)!!
        val rate = (3.5 + 1.0 + 1.0) / 3.0
        assertEquals(78.0 * rate, result.rangeKm, 0.0001)
    }

    @Test fun defaultBaselineIsUsedEvenWhenOemForecastIsAvailable() {
        val result = RangeEstimator().estimate(60.0, 300.0, sessionStartedAtMillis = 0L)!!
        assertEquals(210.0, result.rangeKm, 0.0001)
        assertEquals(RangeEstimator.Source.DEFAULT_BASELINE, result.source)
    }
}
