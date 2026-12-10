package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorCoreAdapterTest {
    private fun estimatorWith(changes: List<Pair<Double, Double>>): RangeEstimator {
        val estimator = RangeEstimator()
        var odo = 100.0
        var soc = 80.0
        var time = 120_000L
        estimator.add(RangeEstimator.Sample(odo, soc, time))
        changes.forEach { (distance, drop) ->
            odo += distance
            soc -= drop
            time += 120_000L
            estimator.add(RangeEstimator.Sample(odo, soc, time))
        }
        return estimator
    }

    @Test
    fun usesOemUntilThreeValidSocChanges() {
        val estimator = estimatorWith(listOf(2.0 to 1.0, 3.0 to 1.0))
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, estimator.estimate(78.0, 250.0)!!.source)
    }

    @Test
    fun acceptsThirteenKilometresAndFivePercentAsEnoughRangeData() {
        // A consolidated whole-trip odometer delta is expected to arrive after
        // the normal 3-minute poll window; keep the implied average speed plausible.
        val estimator = RangeEstimator().apply {
            add(RangeEstimator.Sample(100.0, 80.0, 120_000L))
            add(RangeEstimator.Sample(113.0, 75.0, 1_320_000L))
        }
        val result = estimator.estimate(75.0, 240.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(195.0, result.rangeKm, 0.0001)
        assertEquals(13.0, result.distanceWindowKm, 0.0001)
        assertEquals(38.461538, result.socPer100Km!!, 0.0001)
    }

    @Test
    fun usesThreeLatestSocChangesAndAveragesKmPerPercent() {
        val estimator = estimatorWith(listOf(1.0 to 1.0, 2.0 to 1.0, 3.0 to 1.0, 4.0 to 2.0))
        val result = estimator.estimate(75.0, 250.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(175.0, result.rangeKm, 0.0001)
        assertEquals(9.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun chargingChangeIsExcluded() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 80.0, 120_000))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 240_000, charging = true))
        estimator.add(RangeEstimator.Sample(103.0, 78.0, 360_000))
        estimator.add(RangeEstimator.Sample(106.0, 77.0, 480_000))
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, estimator.estimate(77.0, 250.0)!!.source)
    }
}

