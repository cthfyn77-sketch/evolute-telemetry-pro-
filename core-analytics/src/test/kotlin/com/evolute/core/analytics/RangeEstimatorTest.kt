package com.evolute.core.analytics

import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    @Test
    fun keepsOemUntilEightValidActualOneKmSocChanges() {
        val intervals = (1..7).map { RangeInterval(1.0, 0.5, DataQualityStatus.VALID) }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals("OEM_REMAINS_MILEAGE", result.source)
        assertEquals(250.0, result.rangeKm!!, 0.0)
        assertEquals(7, result.validIntervalCount)
    }

    @Test
    fun usesCoreAfterEightValidSocChanges() {
        val intervals = (1..10).map { RangeInterval(1.0, 0.5, DataQualityStatus.VALID) }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals(8, result.validIntervalCount)
        assertEquals("CORE_RANGE_ESTIMATOR_8_SOC_CHANGES", result.source)
        assertEquals(160.0, result.rangeKm!!, 0.0001)
    }

    @Test
    fun chargingAndTelemetryGapsDoNotCountTowardEightChanges() {
        val intervals = (1..10).map {
            RangeInterval(
                1.0, 0.5, DataQualityStatus.VALID,
                containsCharging = it == 1,
                telemetryGap = it == 2
            )
        }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals(8, result.validIntervalCount)
        assertEquals("CORE_RANGE_ESTIMATOR_8_SOC_CHANGES", result.source)
    }

    @Test
    fun ignoresIntervalsWithMoreThanTwentyPercentSocDrop() {
        val intervals = listOf(RangeInterval(1.0, 20.1, DataQualityStatus.VALID)) +
            (1..7).map { RangeInterval(1.0, 0.5, DataQualityStatus.VALID) }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals("OEM_REMAINS_MILEAGE", result.source)
        assertEquals(7, result.validIntervalCount)
    }
}
