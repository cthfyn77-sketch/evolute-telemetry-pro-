package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    private fun sample(
        soc: Double,
        odo: Double,
        minute: Int,
        charging: Boolean = false,
        online: Boolean = true,
        updatedAt: String? = null
    ) = RangeEstimator.Sample(odo, soc, minute * 60_000L, charging, online, updatedAt)

    @Test
    fun firstValidIntervalGraduallyCorrectsStockRange() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        estimator.add(sample(78.0, 5.0, 10))

        val result = estimator.estimate(78.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        // Measured range is 195 km; 2 SOC points give 25% confidence.
        assertEquals(228.75, result.rangeKm, 0.0001)
        assertEquals(40.0, result.socPer100Km, 0.0001)
        assertEquals(5.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun eightMeasuredSocPointsFullyReplaceStockRange() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(97.0, 7.5, 5))
        estimator.add(sample(94.0, 15.0, 10))
        estimator.add(sample(91.0, 22.5, 15))

        val result = estimator.estimate(91.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_SOC_EFFICIENCY, result.source)
        assertEquals(227.5, result.rangeKm, 0.0001)
        assertEquals(40.0, result.socPer100Km, 0.0001)
        assertEquals(22.5, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun outageRemainsOneAggregateIntervalAndIsNotMultipliedIntoSyntheticSamples() {
        val estimator = RangeEstimator()
        estimator.add(sample(70.0, 100.0, 0))
        estimator.add(sample(67.0, 107.5, 10))
        estimator.add(sample(64.0, 115.0, 20))
        estimator.add(sample(61.0, 122.5, 30))

        val result = estimator.estimate(61.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 61.0, 0.0001)
        assertEquals(22.5, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun offlineMarkersAllowOneAggregateEndpointToEndpointInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 50.0, 0))
        estimator.add(sample(80.0, 50.0, 2, online = false))
        estimator.add(sample(80.0, 50.0, 3, online = false))
        estimator.add(sample(70.0, 75.0, 30))
        estimator.add(sample(60.0, 100.0, 60))

        val result = estimator.estimate(60.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 60.0, 0.0001)
        assertEquals(25.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun repeatedVehicleUpdateTimestampIsIgnored() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(99.0, 1.0, 1, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(98.0, 2.0, 2, updatedAt = "2026-12-01T10:01:00Z"))
        estimator.add(sample(97.0, 3.0, 3, updatedAt = "2026-12-01T10:02:00Z"))
        estimator.add(sample(96.0, 4.0, 4, updatedAt = "2026-12-01T10:03:00Z"))
        estimator.add(sample(95.0, 5.0, 5, updatedAt = "2026-12-01T10:04:00Z"))
        estimator.add(sample(94.0, 6.0, 6, updatedAt = "2026-12-01T10:05:00Z"))
        estimator.add(sample(93.0, 7.0, 7, updatedAt = "2026-12-01T10:06:00Z"))
        estimator.add(sample(92.0, 8.0, 8, updatedAt = "2026-12-01T10:07:00Z"))
        estimator.add(sample(91.0, 9.0, 9, updatedAt = "2026-12-01T10:08:00Z"))

        val result = estimator.estimate(91.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(1.0, result.rangeKm / 91.0, 0.0001)
        assertEquals(9.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun chargingIntervalsAreExcludedAndNewDriveStartsAfterCharge() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        estimator.add(sample(76.0, 10.0, 10))
        estimator.add(sample(90.0, 10.0, 20, charging = true))
        estimator.add(sample(90.0, 10.0, 21))
        estimator.add(sample(87.0, 17.5, 30))
        estimator.add(sample(84.0, 25.0, 40))
        estimator.add(sample(81.0, 32.5, 50))

        val result = estimator.estimate(81.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 81.0, 0.0001)
        assertEquals(22.5, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun stationarySocDropIsNotCountedAsDriving() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(95.0, 0.0, 5))
        estimator.add(sample(92.0, 7.5, 10))
        estimator.add(sample(89.0, 15.0, 15))
        estimator.add(sample(86.0, 22.5, 20))
        val result = estimator.estimate(86.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 86.0, 0.0001)
    }

    @Test
    fun odometerRollbackDoesNotCreateNegativeDistanceInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 100.0, 0))
        estimator.add(sample(99.0, 99.0, 1))
        estimator.add(sample(96.0, 106.5, 10))
        estimator.add(sample(93.0, 114.0, 20))
        estimator.add(sample(90.0, 121.5, 30))
        val result = estimator.estimate(90.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 90.0, 0.0001)
    }

    @Test
    fun partialMeasuredHistoryBlendsWithStockRange() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        estimator.add(sample(76.0, 10.0, 10))
        val result = estimator.estimate(76.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        // 4 SOC points give 50% confidence; measured range is 190 km.
        assertEquals(215.0, result.rangeKm, 0.0001)
    }

    @Test
    fun chargingObservedInsideOutageInvalidatesAggregateInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(90.0, 100.0, 5, charging = true, online = false))
        estimator.add(sample(70.0, 175.0, 20))
        estimator.add(sample(68.0, 180.0, 30))

        val result = estimator.estimate(68.0, 200.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(5.0, result.distanceWindowKm, 0.0001)
        assertEquals(192.5, result.rangeKm, 0.0001)
    }

    @Test
    fun longOutageCanUseAggregateSocDropAboveTwelvePoints() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(65.0, 175.0, 20))

        val result = estimator.estimate(65.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_SOC_EFFICIENCY, result.source)
        assertEquals(325.0, result.rangeKm, 0.0001)
        assertEquals(75.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun returnsNullWhenNeitherMeasuredHistoryNorOemRangeExists() {
        assertNull(RangeEstimator().estimate(80.0, null, sessionStartedAtMillis = 0L))
    }

    @Test
    fun olderVehicleUpdateTimestampIsIgnored() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(99.0, 1.0, 1, updatedAt = "2026-12-01T09:59:00Z"))
        estimator.add(sample(97.0, 2.0, 2, updatedAt = "2026-12-01T10:01:00Z"))
        estimator.add(sample(94.0, 9.5, 10, updatedAt = "2026-12-01T10:02:00Z"))
        estimator.add(sample(91.0, 17.0, 20, updatedAt = "2026-12-01T10:03:00Z"))

        val result = estimator.estimate(91.0, null, sessionStartedAtMillis = 0L)!!
        val expectedKmPerPercent = (2.0 * 0.85 * 0.85 + 7.5 * 0.85 + 7.5) /
            (3.0 * 0.85 * 0.85 + 3.0 * 0.85 + 3.0)
        assertEquals(expectedKmPerPercent, result.rangeKm / 91.0, 0.0001)
        assertEquals(17.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun zeroSocProducesZeroRangeFromMeasuredEfficiency() {
        val estimator = RangeEstimator()
        estimator.add(sample(20.0, 0.0, 0))
        estimator.add(sample(17.0, 7.5, 10))
        estimator.add(sample(14.0, 15.0, 20))
        estimator.add(sample(11.0, 22.5, 30))
        val result = estimator.estimate(0.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(0.0, result.rangeKm, 0.0)
    }
}