package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorCoreAdapterTest {
    private fun estimate(count: Int, chargingAt: Int? = null, drop: Double = 0.5): RangeEstimator.Estimate? {
        val estimator = RangeEstimator()
        for (index in 0..count) {
            estimator.add(
                RangeEstimator.Sample(
                    100.0 + index, 80.0 - index * drop, index * 15_000L,
                    charging = index == chargingAt, online = true
                )
            )
        }
        return estimator.estimate(80.0 - count * drop, 250.0)
    }

    @Test
    fun usesOemUntilEightActualOneKmSocChanges() {
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, estimate(7)!!.source)
    }

    @Test
    fun usesLastEightValidSocChangesAfterThreshold() {
        val result = estimate(8)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_8_SOC_CHANGES, result.source)
        assertEquals(152.0, result.rangeKm, 0.0001)
        assertEquals(8.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun chargingChangeIsExcluded() {
        assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE, estimate(8, chargingAt = 4)!!.source)
    }

    @Test
    fun socJumpIntervalIsExcludedWithoutDiscardingFollowingEightValidChanges() {
        val estimator = RangeEstimator()
        estimator.add(RangeEstimator.Sample(100.0, 100.0, 0))
        estimator.add(RangeEstimator.Sample(101.0, 79.0, 15_000))
        for (index in 2..9) {
            estimator.add(RangeEstimator.Sample(100.0 + index, 79.0 - (index - 1) * 0.5, index * 15_000L))
        }
        val result = estimator.estimate(75.0, 250.0)!!
        assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_8_SOC_CHANGES, result.source)
        assertEquals(150.0, result.rangeKm, 0.0001)
        assertEquals(8.0, result.distanceWindowKm, 0.0001)
    }
}
