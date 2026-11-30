package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    private fun sample(soc: Double, odo: Double, minute: Int, charging: Boolean = false) =
        RangeEstimator.Sample(odo, soc, minute * 60_000L, charging)

    private fun feedIntervals(
        estimator: RangeEstimator,
        startOdo: Double = 0.0,
        startSoc: Double = 100.0,
        intervalConsumptions: List<Double>,
        startMinute: Int = 0
    ): Pair<Double, Double> {
        var soc = startSoc
        var odo = startOdo
        estimator.add(sample(soc, odo, startMinute))
        intervalConsumptions.forEachIndexed { index, consumed ->
            odo += 5.0
            soc -= consumed
            estimator.add(sample(soc, odo, startMinute + index + 1))
        }
        return odo to soc
    }

    @Test fun usesOemUntilEightCompleteFiveKilometreIntervalsExist() {
        val estimator = RangeEstimator()
        val (odo, soc) = feedIntervals(estimator, intervalConsumptions = List(7) { 0.5 })
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(soc, 250.0)?.source)

        estimator.add(sample(soc - 0.5, odo + 5.0, 8))
        val result = estimator.estimate(soc - 0.5, 250.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(960.0, result.rangeKm, 0.001)
        assertEquals(10.0, result.socPer100Km, 0.001)
        assertEquals(40.0, result.distanceWindowKm, 0.001)
    }

    @Test fun interpolatesSocAtFiveKilometreBoundaries() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(98.0, 20.0, 1))
        estimator.add(sample(96.0, 40.0, 2))
        val result = estimator.estimate(96.0, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(960.0, result.rangeKm, 0.001)
        assertEquals(10.0, result.socPer100Km, 0.001)
    }

    @Test fun usesOnlyLatestEightValidFiveKilometreIntervals() {
        val estimator = RangeEstimator()
        val drops = (1..9).map { it.toDouble() }
        val (_, soc) = feedIntervals(estimator, intervalConsumptions = drops)
        val result = estimator.estimate(soc, 120.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(50.0, result.rangeKm, 0.001)
        assertEquals(110.0, result.socPer100Km, 0.001)
        assertEquals(40.0, result.distanceWindowKm, 0.001)
    }

    @Test fun updatesEstimateWithCurrentSocDuringPartialNextFiveKilometres() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(8) { 0.5 })
        val complete = estimator.estimate(96.0, 180.0)!!
        assertEquals(960.0, complete.rangeKm, 0.001)

        estimator.add(sample(95.75, 42.5, 9))
        val partial = estimator.estimate(95.75, 180.0)!!
        assertEquals(957.5, partial.rangeKm, 0.001)
    }

    @Test fun preservesLastValidWindowAcrossTelemetryGap() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(8) { 0.5 })
        estimator.add(sample(95.5, 45.0, 12))
        val result = estimator.estimate(95.5, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(955.0, result.rangeKm, 0.001)
        assertEquals(10.0, result.socPer100Km, 0.001)
    }

    @Test fun doesNotCountMissingDistanceAfterTelemetryGap() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(3) { 0.5 })
        estimator.add(sample(98.0, 20.0, 12))
        var soc = 98.0
        for (index in 1..8) {
            soc -= 0.4
            estimator.add(sample(soc, 20.0 + index * 5.0, 12 + index))
        }
        val result = estimator.estimate(94.8, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(1185.0, result.rangeKm, 0.001)
        assertEquals(8.0, result.socPer100Km, 0.001)
    }

    @Test fun recoversAfterLargeOdometerJumpFollowingTelemetryOutage() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(8) { 0.5 })
        estimator.add(sample(90.0, 100.0, 20))
        var soc = 90.0
        for (index in 1..8) {
            soc -= 0.8
            estimator.add(sample(soc, 100.0 + index * 5.0, 20 + index))
        }
        val result = estimator.estimate(83.6, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(522.5, result.rangeKm, 0.001)
        assertEquals(16.0, result.socPer100Km, 0.001)
        assertEquals(40.0, result.distanceWindowKm, 0.001)
    }

    @Test fun doesNotReusePreGapIntervalsUntilEightNewIntervalsExist() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(99.5, 5.0, 1))
        estimator.add(sample(99.3, 7.5, 10))
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(99.3, 150.0)?.source)
    }

    @Test fun chargingStartsANewConsumptionWindow() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(8) { 0.5 })
        estimator.add(sample(100.0, 40.0, 20, charging = true))
        estimator.add(sample(100.0, 40.0, 21))
        var soc = 100.0
        for (index in 1..7) {
            soc -= 0.4
            estimator.add(sample(soc, 40.0 + index * 5.0, 21 + index))
        }
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(soc, 180.0)?.source)

        soc -= 0.4
        estimator.add(sample(soc, 80.0, 29))
        val result = estimator.estimate(soc, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(1210.0, result.rangeKm, 0.001)
    }

    @Test fun socRiseResetsTheRollingWindow() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(99.5, 5.0, 1))
        estimator.add(sample(99.0, 10.0, 2))
        estimator.add(sample(98.5, 15.0, 3))
        estimator.add(sample(100.0, 17.5, 4))
        var soc = 100.0
        for (index in 1..8) {
            soc -= 0.4
            estimator.add(sample(soc, 17.5 + index * 5.0, 4 + index))
        }
        val result = estimator.estimate(96.8, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, result.source)
        assertEquals(1210.0, result.rangeKm, 0.001)
        assertEquals(8.0, result.socPer100Km, 0.001)
    }

    @Test fun rejectsOdometerRollbackAndOutOfOrderSamples() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 10.0, 1))
        estimator.add(sample(99.0, 15.0, 2))
        estimator.add(sample(98.0, 14.0, 3))
        estimator.add(sample(97.0, 20.0, 0))
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(97.0, 140.0)?.source)
    }

    @Test fun rejectsInvalidSocAndLargeTelemetryJumps() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(101.0, 5.0, 1))
        estimator.add(sample(70.0, 5.0, 2))
        estimator.add(sample(99.0, 35.0, 3))
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(99.0, 140.0)?.source)
    }

    @Test fun clearRemovesCollectedHistory() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(8) { 0.5 })
        assertEquals(RangeEstimator.Source.MEASURED_5_KM, estimator.estimate(96.0, 180.0)?.source)
        estimator.clear()
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(96.0, 180.0)?.source)
    }
}
