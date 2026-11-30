package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    private fun sample(
        soc: Double,
        odo: Double,
        minute: Int,
        charging: Boolean = false,
        online: Boolean = true
    ) = RangeEstimator.Sample(odo, soc, minute * 60_000L, charging, online)

    @Test
    fun initialEstimateUsesLastTwentyHistoricalKilometres() {
        val estimator = RangeEstimator()
        var soc = 100.0
        estimator.add(sample(soc, 0.0, 0))
        (1..21).forEach { km ->
            soc -= km * 0.1
            estimator.add(sample(soc, km.toDouble(), km))
        }

        val result = estimator.estimate(soc, null, sessionStartedAtMillis = 22 * 60_000L)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(115.0, result.socPer100Km, 0.001)
        assertEquals(soc / 1.15, result.rangeKm, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun firstNewKilometreReplacesSevenHistoricalKilometres() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..20).forEach { km -> estimator.add(sample(100.0 - km * 0.2, km.toDouble(), km)) }
        estimator.add(sample(95.2, 21.0, 21))

        val result = estimator.estimate(95.2, null, sessionStartedAtMillis = 20 * 60_000L + 1)!!
        assertEquals(27.5, result.socPer100Km, 0.001)
        assertEquals(95.2 / 0.275, result.rangeKm, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun secondNewKilometreReplacesSixHistoricalKilometres() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..20).forEach { km -> estimator.add(sample(100.0 - km * 0.2, km.toDouble(), km)) }
        estimator.add(sample(95.2, 21.0, 21))
        estimator.add(sample(94.4, 22.0, 22))

        val result = estimator.estimate(94.4, null, sessionStartedAtMillis = 20 * 60_000L + 1)!!
        assertEquals(35.0, result.socPer100Km, 0.001)
        assertEquals(94.4 / 0.35, result.rangeKm, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun afterEightNewKilometresOnlyTheNewEightKilometresRemain() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..20).forEach { km -> estimator.add(sample(100.0 - km * 0.2, km.toDouble(), km)) }
        (1..8).forEach { km ->
            estimator.add(sample(96.0 - km * 0.8, 20.0 + km, 20 + km))
        }

        val result = estimator.estimate(89.6, null, sessionStartedAtMillis = 20 * 60_000L + 1)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(80.0, result.socPer100Km, 0.001)
        assertEquals(89.6 / 0.8, result.rangeKm, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun emptyHistoryUsesThreePointFiveKilometresPerPercent() {
        val estimator = RangeEstimator()
        val result = estimator.estimate(80.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.DEFAULT_3_5_KM_PER_PERCENT, result.source)
        assertEquals(280.0, result.rangeKm, 0.001)
        assertEquals(100.0 / 3.5, result.socPer100Km, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun insufficientHistoryAlsoUsesThreePointFiveKilometresPerPercent() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        (1..5).forEach { km -> estimator.add(sample(80.0 - km * 0.7, km.toDouble(), km)) }

        val result = estimator.estimate(76.5, null, sessionStartedAtMillis = 6 * 60_000L)!!
        assertEquals(RangeEstimator.Source.DEFAULT_3_5_KM_PER_PERCENT, result.source)
        assertEquals(76.5 * 3.5, result.rangeKm, 0.001)
    }

    @Test
    fun firstRealKilometreReplacesOneOfEightDefaultIntervals() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        estimator.add(sample(79.0, 1.0, 1))

        val result = estimator.estimate(79.0, null, sessionStartedAtMillis = 0L)!!
        val expectedAverage = (7.0 / 3.5 + 1.0) / 8.0
        assertEquals(RangeEstimator.Source.DEFAULT_3_5_KM_PER_PERCENT, result.source)
        assertEquals(expectedAverage * 100.0, result.socPer100Km, 0.001)
        assertEquals(79.0 / expectedAverage, result.rangeKm, 0.001)
    }

    @Test
    fun eightActualKilometresReplaceAllDefaultIntervals() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        (1..8).forEach { km -> estimator.add(sample(80.0 - km * 0.5, km.toDouble(), km)) }

        val result = estimator.estimate(76.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(152.0, result.rangeKm, 0.001)
    }

    @Test
    fun twelveKilometreOutageCreatesEightRecoveredIntervalsAtAggregateRate() {
        val estimator = RangeEstimator()
        estimator.add(sample(70.0, 100.0, 0))
        estimator.add(sample(58.0, 112.0, 10))

        val result = estimator.estimate(58.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.RECOVERED_GAP, result.source)
        assertEquals(100.0, result.socPer100Km, 0.001)
        assertEquals(58.0, result.rangeKm, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test
    fun realKilometresGraduallyReplaceRecoveredOutageIntervals() {
        val estimator = RangeEstimator()
        estimator.add(sample(70.0, 100.0, 0))
        estimator.add(sample(58.0, 112.0, 10))
        estimator.add(sample(57.5, 113.0, 11))

        val result = estimator.estimate(57.5, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.RECOVERED_GAP, result.source)
        assertEquals(93.75, result.socPer100Km, 0.001)
        assertEquals(57.5 / 0.9375, result.rangeKm, 0.001)
    }

    @Test
    fun chargeRebasesSocWithoutCountingChargeAndKeepsHistoricalConsumption() {
        val estimator = RangeEstimator()
        estimator.add(sample(70.0, 0.0, 0))
        (1..8).forEach { km -> estimator.add(sample(70.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(90.0, 8.0, 10, charging = true))
        estimator.add(sample(90.0, 8.0, 11))

        (1..7).forEach { km -> estimator.add(sample(90.0 - km * 0.4, 8.0 + km, 11 + km)) }
        val afterSeven = estimator.estimate(87.2, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, afterSeven.source)
        assertEquals(41.25, afterSeven.socPer100Km, 0.001)

        estimator.add(sample(86.8, 16.0, 19))
        val afterEight = estimator.estimate(86.8, null, sessionStartedAtMillis = 0L)!!
        assertEquals(40.0, afterEight.socPer100Km, 0.001)
        assertEquals(86.8 / 0.4, afterEight.rangeKm, 0.001)
    }

    @Test
    fun stationarySocIncreaseWithoutChargingFlagIsTreatedAsCharge() {
        val estimator = RangeEstimator()
        estimator.add(sample(60.0, 10.0, 0))
        estimator.add(sample(80.0, 10.0, 10))
        (1..8).forEach { km -> estimator.add(sample(80.0 - km * 0.5, 10.0 + km, 10 + km)) }

        val result = estimator.estimate(76.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(152.0, result.rangeKm, 0.001)
    }

    @Test
    fun socIncreaseWhileDrivingIsIncludedAsRegeneration() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        (1..7).forEach { km -> estimator.add(sample(80.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(76.8, 8.0, 8))

        val result = estimator.estimate(76.8, null, sessionStartedAtMillis = 0L)!!
        val expectedAverage = (7.0 * 0.5 - 0.3) / 8.0
        assertEquals(expectedAverage * 100.0, result.socPer100Km, 0.001)
        assertEquals(76.8 / expectedAverage, result.rangeKm, 0.001)
    }

    @Test
    fun parkedSocDropIsNotAttributedToDrivingDistance() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..4).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(97.0, 4.0, 5))
        (1..4).forEach { km -> estimator.add(sample(97.0 - km * 0.5, 4.0 + km, 5 + km)) }

        val result = estimator.estimate(95.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(190.0, result.rangeKm, 0.001)
    }

    @Test
    fun negativeCurrentWindowKeepsLastPositiveForecast() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        (1..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        (1..8).forEach { km -> estimator.add(sample(96.0 + km * 0.1, 8.0 + km, 8 + km)) }

        val result = estimator.estimate(96.8, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.LAST_VALID, result.source)
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(96.8 / 0.5, result.rangeKm, 0.001)
    }

    @Test
    fun zeroSocAlwaysProducesZeroKilometres() {
        val result = RangeEstimator().estimate(0.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(0.0, result.rangeKm, 0.0)
    }

    @Test
    fun restoresTheSameEstimateWhenHistoryIsReplayedAfterRestart() {
        val persisted = (0..12).map { km ->
            sample(90.0 - km * 0.4, km.toDouble(), km)
        }
        val first = RangeEstimator()
        persisted.forEach(first::add)
        val beforeRestart = first.estimate(85.2, null, sessionStartedAtMillis = 13 * 60_000L)!!

        val restored = RangeEstimator()
        persisted.forEach(restored::add)
        val afterRestart = restored.estimate(85.2, null, sessionStartedAtMillis = 13 * 60_000L)!!
        assertEquals(beforeRestart.rangeKm, afterRestart.rangeKm, 0.0001)
        assertEquals(beforeRestart.socPer100Km, afterRestart.socPer100Km, 0.0001)
        assertEquals(beforeRestart.source, afterRestart.source)
    }

    @Test
    fun outageWithOfflineRowsUsesLastOnlineValuesForRecovery() {
        val estimator = RangeEstimator()
        estimator.add(sample(70.0, 100.0, 0))
        estimator.add(sample(70.0, 100.0, 2, online = false))
        estimator.add(sample(70.0, 100.0, 3, online = false))
        estimator.add(sample(58.0, 112.0, 10))

        val result = estimator.estimate(58.0, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.RECOVERED_GAP, result.source)
        assertEquals(100.0, result.socPer100Km, 0.001)
    }

    @Test
    fun zeroOrNegativeConsumptionWithoutPriorPositiveWindowUsesFallback() {
        val estimator = RangeEstimator()
        estimator.add(sample(80.0, 0.0, 0))
        (1..8).forEach { km -> estimator.add(sample(80.0 + km * 0.1, km.toDouble(), km)) }

        val result = estimator.estimate(80.8, null, sessionStartedAtMillis = 0L)!!
        assertEquals(RangeEstimator.Source.DEFAULT_3_5_KM_PER_PERCENT, result.source)
        assertEquals(80.8 * 3.5, result.rangeKm, 0.001)
    }
}
