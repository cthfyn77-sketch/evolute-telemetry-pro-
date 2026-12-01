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
    fun usesOemForecastUntilRealConsumptionIsObserved() {
        val result = RangeEstimator().estimate(80.0, 240.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.OEM_RANGE, result.source)
        assertEquals(240.0, result.rangeKm, 0.0001)
        assertEquals(100.0 / 3.0, result.socPer100Km, 0.0001)
        assertEquals(0.0, result.distanceWindowKm, 0.0)
    }

    @Test
    fun firstRealObservationReplacesOneOfEightOemSeededValues() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        estimator.add(sample(79.0, 2.0, 5))

        val result = estimator.estimate(79.0, 237.0, sessionStartedAtMillis = 0L)!!
        val expectedRate = (7.0 * 3.0 + 2.0) / 8.0
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(79.0 * expectedRate, result.rangeKm, 0.0001)
        assertEquals(100.0 / expectedRate, result.socPer100Km, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun eightRealObservationsCompletelyReplaceOemSeed() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..8).forEach { n -> estimator.add(sample(100.0 - n, n * 2.0, n * 5)) }

        val result = estimator.estimate(92.0, 276.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_SOC_EFFICIENCY, result.source)
        assertEquals(184.0, result.rangeKm, 0.0001)
        assertEquals(50.0, result.socPer100Km, 0.0001)
        assertEquals(16.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun ninthRealObservationReplacesOldestRealObservationInRollingWindow() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..8).forEach { n -> estimator.add(sample(100.0 - n, n * 2.0, n * 5)) }
        estimator.add(sample(91.0, 20.0 + 4.0, 45))

        val result = estimator.estimate(91.0, 273.0, sessionStartedAtMillis = 0L)!!
        val expectedRate = (7.0 * 2.0 + 4.0) / 8.0
        assertEquals(RangeEstimator.Source.MEASURED_SOC_EFFICIENCY, result.source)
        assertEquals(91.0 * expectedRate, result.rangeKm, 0.0001)
        assertEquals(100.0 / expectedRate, result.socPer100Km, 0.0001)
        assertEquals(18.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun outageIsOneAggregateRealObservationAndReplacesOnlyOneSeedSlot() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(70.0, 125.0, 30))

        val result = estimator.estimate(70.0, 210.0, sessionStartedAtMillis = 0L)!!
        val expectedRate = (7.0 * 3.0 + 2.5) / 8.0
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(70.0 * expectedRate, result.rangeKm, 0.0001)
        assertEquals(25.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun offlineMarkersAllowEndpointToEndpointGapMeasurement() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 50.0, 0))
        estimator.add(sample(80.0, 50.0, 2, online = false))
        estimator.add(sample(70.0, 75.0, 30))

        val result = estimator.estimate(70.0, 210.0, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(25.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun chargingObservedInsideOutageInvalidatesAggregateInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(90.0, 100.0, 5, charging = true, online = false))
        estimator.add(sample(70.0, 175.0, 20))
        estimator.add(sample(68.0, 180.0, 30))

        val result = estimator.estimate(68.0, 204.0, sessionStartedAtMillis = 0L)!!
        val expectedRate = (7.0 * 3.0 + 2.5) / 8.0
        assertEquals(RangeEstimator.Source.BLENDED_SOC_EFFICIENCY, result.source)
        assertEquals(5.0, result.distanceWindowKm, 0.0001)
        assertEquals(68.0 * expectedRate, result.rangeKm, 0.0001)
    }

    @Test
    fun stationarySocDropIsNotCountedAsDriving() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(95.0, 0.0, 5))
        estimator.add(sample(92.0, 7.5, 10))
        estimator.add(sample(89.0, 15.0, 15))

        val result = estimator.estimate(89.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 89.0, 0.0001)
    }

    @Test
    fun odometerRollbackDoesNotCreateNegativeDistanceInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 100.0, 0))
        estimator.add(sample(99.0, 99.0, 1))
        estimator.add(sample(96.0, 106.5, 10))
        estimator.add(sample(93.0, 114.0, 20))

        val result = estimator.estimate(93.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(2.5, result.rangeKm / 93.0, 0.0001)
    }

    @Test
    fun repeatedVehicleUpdateTimestampIsIgnored() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(99.0, 1.0, 1, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(98.0, 2.0, 2, updatedAt = "2026-12-01T10:01:00Z"))

        val result = estimator.estimate(98.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(1.0, result.rangeKm / 98.0, 0.0001)
        assertEquals(2.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun olderVehicleUpdateTimestampIsIgnored() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0, updatedAt = "2026-12-01T10:00:00Z"))
        estimator.add(sample(99.0, 1.0, 1, updatedAt = "2026-12-01T09:59:00Z"))
        estimator.add(sample(98.0, 2.0, 2, updatedAt = "2026-12-01T10:01:00Z"))
        estimator.add(sample(97.0, 3.0, 3, updatedAt = "2026-12-01T10:02:00Z"))

        val result = estimator.estimate(97.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(1.0, result.rangeKm / 97.0, 0.0001)
        assertEquals(3.0, result.distanceWindowKm, 0.0001)
    }

    @Test
    fun returnsNullWhenNeitherOemForecastNorMeasuredHistoryExists() {
        assertNull(RangeEstimator().estimate(80.0, null, sessionStartedAtMillis = 0L))
    }

    @Test
    fun longGapMayContainLargeAggregateSocDrop() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 100.0, 0))
        estimator.add(sample(65.0, 175.0, 20))

        val result = estimator.estimate(65.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(5.0, result.rangeKm / 65.0, 0.0001)
        assertEquals(75.0, result.distanceWindowKm, 0.0001)
    }
}
