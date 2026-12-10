package com.evolute.core.analytics

import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    @Test
    fun keepsOemUntilThreeValidSocChanges() {
        val intervals = (1..2).map { RangeInterval(2.0, 1.0, DataQualityStatus.VALID) }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals("OEM_REMAINS_MILEAGE", result.source)
        assertEquals(250.0, result.rangeKm!!, 0.0)
        assertEquals(2, result.validIntervalCount)
    }

    @Test
    fun acceptsOneConsolidatedIntervalWhenItContainsAtLeastThreeSocPercentagePoints() {
        val result = RangeEstimator().estimate(
            75.0,
            listOf(RangeInterval(13.0, 5.0, DataQualityStatus.VALID)),
            240.0
        )
        assertEquals("CORE_RANGE_ESTIMATOR_3_SOC_CHANGES", result.source)
        assertEquals(195.0, result.rangeKm!!, 0.0001)
        assertEquals(1, result.validIntervalCount)
    }

    @Test
    fun smoothsKmPerSocPercentAcrossLastThreeChanges() {
        val intervals = listOf(
            RangeInterval(2.0, 1.0, DataQualityStatus.VALID), // 2 km/%
            RangeInterval(3.0, 1.0, DataQualityStatus.VALID), // 3 km/%
            RangeInterval(4.0, 2.0, DataQualityStatus.VALID), // 2 km/%
            RangeInterval(8.0, 2.0, DataQualityStatus.VALID)  // 4 km/%
        )
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals(3, result.validIntervalCount)
        assertEquals("CORE_RANGE_ESTIMATOR_3_SOC_CHANGES", result.source)
        assertEquals(240.0, result.rangeKm!!, 0.0001)
    }

    @Test
    fun chargingAndTelemetryGapsDoNotCountAsSocChanges() {
        val intervals = listOf(
            RangeInterval(2.0, 1.0, DataQualityStatus.VALID, containsCharging = true),
            RangeInterval(2.0, 1.0, DataQualityStatus.VALID, telemetryGap = true),
            RangeInterval(2.0, 1.0, DataQualityStatus.VALID),
            RangeInterval(3.0, 1.0, DataQualityStatus.VALID),
            RangeInterval(4.0, 2.0, DataQualityStatus.VALID)
        )
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals(3, result.validIntervalCount)
        assertEquals("CORE_RANGE_ESTIMATOR_3_SOC_CHANGES", result.source)
    }

    @Test
    fun ignoresUnreasonableSocDropPerKilometre() {
        val intervals = listOf(RangeInterval(0.1, 3.0, DataQualityStatus.VALID)) +
            (1..2).map { RangeInterval(2.0, 1.0, DataQualityStatus.VALID) }
        val result = RangeEstimator().estimate(80.0, intervals, 250.0)
        assertEquals("OEM_REMAINS_MILEAGE", result.source)
        assertEquals(2, result.validIntervalCount)
    }
}
