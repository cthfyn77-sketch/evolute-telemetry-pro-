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
            odo += 1.0
            soc -= consumed
            estimator.add(sample(soc, odo, startMinute + index + 1))
        }
        return odo to soc
    }

    @Test fun usesOemUntilTwentyCompleteOneKilometreIntervalsExist() {
        val estimator = RangeEstimator()
        val (odo, soc) = feedIntervals(estimator, intervalConsumptions = List(19) { 0.5 })
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(soc, 250.0)?.source)

        estimator.add(sample(soc - 0.5, odo + 1.0, 20))
        val result = estimator.estimate(soc - 0.5, 250.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(180.0, result.rangeKm, 0.001)
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun interpolatesSocAtOneKilometreBoundaries() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        // Two half-kilometre readings per kilometre exercise interpolation
        // without violating the estimator's maximum sample-distance guard.
        for (halfKm in 1..40) {
            estimator.add(sample(
                100.0 - halfKm * 0.25,
                halfKm * 0.5,
                halfKm
            ))
        }
        val result = estimator.estimate(90.0, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(180.0, result.rangeKm, 0.001)
        assertEquals(50.0, result.socPer100Km, 0.001)
    }

    @Test fun keepsKilometresWithNoDisplayedSocChangeInTheWindow() {
        val estimator = RangeEstimator()
        val (_, soc) = feedIntervals(
            estimator,
            intervalConsumptions = List(10) { 0.5 } + List(10) { 0.0 }
        )
        val result = estimator.estimate(soc, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(25.0, result.socPer100Km, 0.001)
        assertEquals(380.0, result.rangeKm, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun usesOnlyLatestTwentyKilometres() {
        val estimator = RangeEstimator()
        val drops = List(20) { 0.1 } + List(20) { 0.5 }
        val (_, soc) = feedIntervals(estimator, intervalConsumptions = drops)
        val result = estimator.estimate(soc, 120.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun includesStationarySocLossWithoutAddingDistance() {
        val estimator = RangeEstimator()
        val (odo, soc) = feedIntervals(estimator, intervalConsumptions = List(20) { 0.5 })
        estimator.add(sample(soc - 0.5, odo, 21))
        val result = estimator.estimate(soc - 0.5, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(52.5, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
        assertEquals(170.476190476, result.rangeKm, 0.001)
    }

    @Test fun includesPartialDrivingAndParkedLossInRollingConsumption() {
        val estimator = RangeEstimator()
        val (odo, soc) = feedIntervals(estimator, intervalConsumptions = List(20) { 0.5 })
        estimator.add(sample(soc - 0.2, odo + 0.5, 21))
        estimator.add(sample(soc - 0.5, odo + 0.5, 22))
        val result = estimator.estimate(soc - 0.5, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(52.5, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun carriesStationaryLossIntoFirstCompletedKilometre() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(99.5, 0.0, 1))
        estimator.add(sample(99.0, 1.0, 2))
        for (index in 2..20) {
            estimator.add(sample(99.0 - (index - 1) * 0.5, index.toDouble(), index + 1))
        }
        val result = estimator.estimate(89.5, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(52.5, result.socPer100Km, 0.001)
    }

    @Test fun preservesLastValidWindowAcrossTelemetryGapButRestartsAfterGap() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(20) { 0.5 })
        estimator.add(sample(89.5, 21.0, 25))
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimator.estimate(89.5, 180.0)!!.source)

    }

    @Test fun chargingStartsANewConsumptionWindow() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(20) { 0.5 })
        estimator.add(sample(100.0, 20.0, 30, charging = true))
        estimator.add(sample(100.0, 20.0, 31))
        var soc = 100.0
        for (index in 1..19) {
            soc -= 0.5
            estimator.add(sample(soc, 20.0 + index, 31 + index))
        }
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(soc, 180.0)?.source)
        soc -= 0.5
        estimator.add(sample(soc, 40.0, 51))
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimator.estimate(soc, 180.0)?.source)
    }

    @Test fun socRiseResetsTheRollingWindow() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(99.5, 1.0, 1))
        estimator.add(sample(99.0, 2.0, 2))
        estimator.add(sample(100.0, 2.0, 3))
        var soc = 100.0
        for (index in 1..20) {
            soc -= 0.5
            estimator.add(sample(soc, 2.0 + index, 3 + index))
        }
        val result = estimator.estimate(soc, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(50.0, result.socPer100Km, 0.001)
    }

    @Test fun rejectsOdometerRollbackAndOutOfOrderSamples() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 10.0, 1))
        estimator.add(sample(99.0, 11.0, 2))
        estimator.add(sample(98.0, 10.5, 3))
        estimator.add(sample(97.0, 12.0, 0))
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(97.0, 140.0)?.source)
    }

    @Test fun clearRemovesCollectedHistory() {
        val estimator = RangeEstimator()
        feedIntervals(estimator, intervalConsumptions = List(20) { 0.5 })
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimator.estimate(90.0, 180.0)?.source)
        estimator.clear()
        assertEquals(RangeEstimator.Source.OEM_FALLBACK, estimator.estimate(90.0, 180.0)?.source)
    }
}
