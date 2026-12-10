package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RangeEstimatorTest {
    @Test
    fun fallsBackToOemUntilThreeValidSocChanges() {
        val estimator = RangeEstimator()
        for (i in 0..2) {
            estimator.add(RangeEstimator.Sample(100.0 + i, 80.0 - i, (i + 1) * 30_000L))
        }

        val result = estimator.estimate(78.0, 240.0)!!
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, result.source)
        assertEquals(240.0, result.rangeKm, 0.0001)
    }

    @Test
    fun calculatesFromThreeActualSocChanges() {
        val estimator = RangeEstimator()
        for (i in 0..3) {
            estimator.add(RangeEstimator.Sample(100.0 + i, 80.0 - i, (i + 1) * 30_000L))
        }

        val result = estimator.estimate(77.0, 240.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(77.0, result.rangeKm, 0.0001)
        assertEquals(3.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun doesNotTreatOneLargeJumpAsThreeSocChanges() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 80.0, 30_000L))
        estimator.add(RangeEstimator.Sample(105.0, 77.5, 210_000L))

        val result = estimator.estimate(77.5, 230.0)!!
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, result.source)
    }

    @Test
    fun countsOdometerAndSocAcrossLongGapWhenSocDoesNotRise() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 80.0, 30_000L))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 60_000L))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 360_000L, online = false))
        estimator.add(RangeEstimator.Sample(103.0, 78.0, 390_000L))
        estimator.add(RangeEstimator.Sample(104.0, 77.0, 420_000L))
        estimator.add(RangeEstimator.Sample(105.0, 76.0, 450_000L))

        val result = estimator.estimate(76.0, 230.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(101.333333, result.rangeKm, 0.001)
        assertEquals(4.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun excludesLongGapWhenReconnectSocHasIncreased() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 80.0, 30_000L))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 60_000L))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 360_000L, online = false))
        estimator.add(RangeEstimator.Sample(103.0, 80.0, 390_000L))
        estimator.add(RangeEstimator.Sample(104.0, 79.0, 420_000L))
        estimator.add(RangeEstimator.Sample(105.0, 78.0, 450_000L))

        val result = estimator.estimate(78.0, 230.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(78.0, result.rangeKm, 0.0001)
        assertEquals(3.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun accumulatesOdometerDistanceAcrossStableSocSamples() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 80.0, 15_000L))
        estimator.add(RangeEstimator.Sample(101.0, 80.0, 60_000L))
        estimator.add(RangeEstimator.Sample(102.0, 79.5, 90_000L))
        estimator.add(RangeEstimator.Sample(103.0, 79.5, 120_000L))
        estimator.add(RangeEstimator.Sample(104.0, 79.0, 150_000L))
        estimator.add(RangeEstimator.Sample(105.0, 79.0, 180_000L))
        estimator.add(RangeEstimator.Sample(106.0, 78.5, 210_000L))
        estimator.add(RangeEstimator.Sample(107.0, 78.0, 240_000L))
        estimator.add(RangeEstimator.Sample(108.0, 78.0, 270_000L))
        estimator.add(RangeEstimator.Sample(109.0, 77.5, 300_000L))
        estimator.add(RangeEstimator.Sample(110.0, 77.0, 330_000L))

        val result = estimator.estimate(77.0, 240.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES, result.source)
        assertEquals(256.6666667, result.rangeKm, 0.0001)
        assertEquals(10.0, result.distanceWindowKm, 0.0001)
    }
}
