package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class RangeEstimatorTest {
    private fun sample(soc: Double, odo: Double, minute: Int, charging: Boolean = false, online: Boolean = true) =
        RangeEstimator.Sample(odo, soc, minute * 60_000L, charging, online)

    @Test fun waitsForEightCompleteKilometreIntervalsBeforeEstimating() {
        val estimator = RangeEstimator()
        (0..7).forEach { km -> estimator.add(sample(100.0 - km * 0.4, km.toDouble(), km)) }
        assertNull(estimator.estimate(97.2, 250.0))

        estimator.add(sample(96.8, 8.0, 8))
        val result = estimator.estimate(96.8, 250.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(242.0, result.rangeKm, 0.001)
        assertEquals(40.0, result.socPer100Km, 0.001)
        assertEquals(8.0, result.distanceWindowKm, 0.001)
    }

    @Test fun interpolatesSocAtWholeKilometreBoundaries() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(98.4, 4.0, 1))
        estimator.add(sample(96.8, 8.0, 2))
        val result = estimator.estimate(96.8, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(242.0, result.rangeKm, 0.001)
        assertEquals(40.0, result.socPer100Km, 0.001)
    }

    @Test fun keepsOnlyLatestTwentyValidKilometreIntervals() {
        val estimator = RangeEstimator()
        var soc = 100.0
        estimator.add(sample(soc, 0.0, 0))
        (1..21).forEach { km ->
            soc -= km * 0.1
            estimator.add(sample(soc, km.toDouble(), km))
        }
        // The oldest 0.1% interval falls out; the latest twenty average 1.15%/km.
        val result = estimator.estimate(soc, 120.0)!!
        assertEquals(soc / 1.15, result.rangeKm, 0.001)
        assertEquals(115.0, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun updatesEstimateWithCurrentSocDuringPartialNextInterval() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        val complete = estimator.estimate(96.0, 180.0)!!
        assertEquals(192.0, complete.rangeKm, 0.001)

        estimator.add(sample(95.75, 8.5, 9))
        val partial = estimator.estimate(95.75, 180.0)!!
        assertEquals(191.5, partial.rangeKm, 0.001)
    }

    @Test fun preservesLastValidWindowAcrossTelemetryGap() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(95.5, 8.5, 12))
        val result = estimator.estimate(95.5, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(191.0, result.rangeKm, 0.001)
        assertEquals(50.0, result.socPer100Km, 0.001)
    }

    @Test fun doesNotCountMissingDistanceAfterTelemetryGap() {
        val estimator = RangeEstimator()
        (0..4).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(98.0, 4.5, 10)) // gap: unfinished interval restarts here
        (1..8).forEach { km ->
            estimator.add(sample(98.0 - km * 0.4, 4.5 + km, 10 + km))
        }
        val result = estimator.estimate(94.8, 180.0)!!
        assertEquals(237.0, result.rangeKm, 0.001)
        assertEquals(40.0, result.socPer100Km, 0.001)
    }

    @Test fun recoversAfterLargeOdometerJumpFollowingTelemetryOutage() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        // The restored reading is more than 5 km ahead, but follows a long outage.
        estimator.add(sample(90.0, 20.0, 20))
        (1..8).forEach { km ->
            estimator.add(sample(90.0 - km * 0.8, 20.0 + km, 20 + km))
        }
        val result = estimator.estimate(83.6, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(104.5, result.rangeKm, 0.001)
        assertEquals(80.0, result.socPer100Km, 0.001)
    }

    @Test fun doesNotEstimateFromFewerThanEightValidIntervalsAcrossTelemetryGap() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(99.5, 1.0, 1))
        estimator.add(sample(99.3, 1.5, 10))
        assertNull(estimator.estimate(99.3, 150.0))
    }

    @Test fun preservesRollingWindowAcrossChargingSessionsIncludingLargeChargeWhileAppWasClosed() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(70.0 - km * 0.5, km.toDouble(), km)) }
        // A 34% increase can happen while the app is closed; it must be
        // retained as a boundary marker rather than rejected as bad telemetry.
        estimator.add(sample(100.0, 8.0, 20)) // charge completed while app was closed
        estimator.add(sample(100.0, 8.0, 21))

        // Seven post-charge intervals must combine with the latest valid
        // pre-charge interval instead of forcing the estimator back to OEM.
        (1..7).forEach { km -> estimator.add(sample(100.0 - km * 0.4, 8.0 + km, 21 + km)) }
        val afterSevenKm = estimator.estimate(97.2, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, afterSevenKm.source)
        assertEquals(41.25, afterSevenKm.socPer100Km, 0.001)
        assertEquals(97.2 / 0.4125, afterSevenKm.rangeKm, 0.001)

        // Once eight new intervals exist, the rolling window contains only
        // post-charge consumption and naturally adapts to the new conditions.
        estimator.add(sample(96.8, 16.0, 29))
        val result = estimator.estimate(96.8, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(242.0, result.rangeKm, 0.001)
    }

    @Test fun pluggedInSamplesBreakIntervalsButKeepEarlierValidConsumption() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(96.0, 8.0, 20, charging = true))
        estimator.add(sample(100.0, 8.0, 21))
        (1..7).forEach { km -> estimator.add(sample(100.0 - km * 0.4, 8.0 + km, 21 + km)) }

        val result = estimator.estimate(97.2, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(41.25, result.socPer100Km, 0.001)
    }

    @Test fun smallSocRiseBelowResetThresholdDoesNotCreateAChargeBoundary() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }

        // A 0.19-point increase is within the estimator's noise/regen tolerance.
        // It must not be mistaken for a confirmed charge/reset boundary.
        estimator.add(sample(96.19, 8.0, 9))
        (1..8).forEach { km ->
            estimator.add(sample(96.19 - km * 0.4, 8.0 + km, 9 + km))
        }

        val result = estimator.estimate(92.99, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        // The first post-rise kilometre includes the tolerated 0.19-point rise;
        // the rolling window then contains that interval and seven 0.4 intervals.
        assertEquals(37.625, result.socPer100Km, 0.001)
        assertEquals(92.99 / 0.37625, result.rangeKm, 0.001)

        // At exactly 0.20 points the rise crosses the reset threshold.
        val thresholdEstimator = RangeEstimator()
        (0..8).forEach { km ->
            thresholdEstimator.add(sample(100.0 - km * 0.5, km.toDouble(), km))
        }
        thresholdEstimator.add(sample(96.2, 8.0, 9))
        (1..8).forEach { km ->
            thresholdEstimator.add(sample(96.2 - km * 0.4, 8.0 + km, 9 + km))
        }
        val thresholdResult = thresholdEstimator.estimate(93.0, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, thresholdResult.source)
        assertEquals(40.0, thresholdResult.socPer100Km, 0.001)
        assertEquals(93.0 / 0.4, thresholdResult.rangeKm, 0.001)
    }

    @Test fun socRiseRestartsCurrentIntervalWithoutDiscardingValidHistory() {
        val estimator = RangeEstimator()
        (0..4).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(100.0, 4.5, 5))

        (1..7).forEach { km -> estimator.add(sample(100.0 - km * 0.4, 4.5 + km, 5 + km)) }
        val afterSevenKm = estimator.estimate(97.2, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, afterSevenKm.source)
        assertEquals(41.25, afterSevenKm.socPer100Km, 0.001)

        estimator.add(sample(96.8, 12.5, 13))
        val result = estimator.estimate(96.8, 180.0)!!
        assertEquals(242.0, result.rangeKm, 0.001)
        assertEquals(40.0, result.socPer100Km, 0.001)
    }

    @Test fun offlineMarkerBreaksShortOutageWithoutDiscardingEarlierValidIntervals() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }

        // A brief outage is shorter than the generic 3-minute gap threshold,
        // but the explicit offline marker must still break continuity.
        // Offline SOC/odometer fields can be stale; the row still must act as
        // a boundary even when those measurements look discontinuous.
        estimator.add(RangeEstimator.Sample(7.0, 10.0, 9 * 60_000L, online = false))
        estimator.add(sample(96.0, 8.0, 10))
        (1..7).forEach { km -> estimator.add(sample(96.0 - km * 0.4, 8.0 + km, 10 + km)) }

        val result = estimator.estimate(93.2, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        // Seven post-outage intervals plus the latest valid pre-outage interval.
        assertEquals(41.25, result.socPer100Km, 0.001)
    }

    @Test fun recoversAfterConfirmedOdometerResetAndKeepsHistoricalWindow() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, 10.0 + km, km)) }

        // A lower counter is held until the following reading confirms
        // that the new counter is progressing below the old value.
        estimator.add(sample(95.8, 0.0, 9))
        estimator.add(sample(95.3, 1.0, 10))
        (1..8).forEach { km ->
            estimator.add(sample(95.3 - km * 0.4, 1.0 + km, 10 + km))
        }

        val result = estimator.estimate(92.1, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(40.0, result.socPer100Km, 0.001)
        assertEquals(92.1 / 0.4, result.rangeKm, 0.001)
    }

    @Test fun ignoresSingleRollbackGlitchWhenOdometerReturnsToPreviousRange() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, 10.0 + km, km)) }

        estimator.add(sample(95.9, 17.0, 9)) // transient bad odometer reading
        estimator.add(sample(95.75, 18.5, 10)) // counter returns above its prior value
        estimator.add(sample(95.25, 19.5, 11))

        val result = estimator.estimate(95.25, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(50.0, result.socPer100Km, 0.001)
    }


    @Test fun restoresPendingOdometerResetCandidateWhenHistoryIsReplayedAfterRestart() {
        // SQLite persists every raw sample, including the first lower reading.
        // The in-memory estimator is deliberately discarded before confirmation.
        val persisted = mutableListOf<RangeEstimator.Sample>()
        val firstProcess = RangeEstimator()
        (0..8).forEach { km ->
            val point = sample(100.0 - km * 0.5, 10.0 + km, km)
            persisted.add(point)
            firstProcess.add(point)
        }
        val resetCandidate = sample(95.8, 0.0, 9)
        persisted.add(resetCandidate)
        firstProcess.add(resetCandidate)
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, firstProcess.estimate(95.8, 180.0)?.source)

        // On app restart the estimator replays persisted points, rebuilding
        // its pending rollback state before the next live sample arrives.
        val restored = RangeEstimator()
        persisted.forEach(restored::add)
        val confirmation = sample(95.3, 1.0, 10)
        persisted.add(confirmation)
        restored.add(confirmation)
        (1..8).forEach { km ->
            val point = sample(95.3 - km * 0.4, 1.0 + km, 10 + km)
            persisted.add(point)
            restored.add(point)
        }

        val result = restored.estimate(92.1, 180.0)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(40.0, result.socPer100Km, 0.001)
        assertEquals(92.1 / 0.4, result.rangeKm, 0.001)
    }

    @Test fun rejectsOdometerRollbackAndOutOfOrderSamples() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 10.0, 1))
        estimator.add(sample(99.0, 9.0, 2))
        estimator.add(sample(98.0, 11.0, 0))
        assertNull(estimator.estimate(98.0, 140.0))
    }

    @Test fun rejectsInvalidSocAndLargeTelemetryJumps() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(101.0, 1.0, 1))
        estimator.add(sample(70.0, 1.0, 2))
        estimator.add(sample(99.0, 7.0, 3))
        assertNull(estimator.estimate(99.0, 140.0))
    }


    @Test fun unchangedSocCountsAsZeroConsumptionInterval() {
        val estimator = RangeEstimator()
        estimator.add(sample(100.0, 0.0, 0))
        estimator.add(sample(100.0, 1.0, 1))
        (2..9).forEach { km -> estimator.add(sample(100.0 - (km - 1) * 0.5, km.toDouble(), km)) }
        val result = estimator.estimate(96.5, null)!!
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, result.source)
        assertEquals(43.75, result.socPer100Km, 0.001)
        assertEquals(20.0, result.distanceWindowKm, 0.001)
    }

    @Test fun parkedSocDropIsNotAttributedToDrivingDistance() {
        val estimator = RangeEstimator()
        (0..7).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        estimator.add(sample(94.5, 7.0, 8))
        estimator.add(sample(94.0, 8.0, 9))
        (1..7).forEach { km -> estimator.add(sample(94.0 - km * 0.5, 8.0 + km, 9 + km)) }
        val result = estimator.estimate(90.5, null)!!
        assertEquals(50.0, result.socPer100Km, 0.001)
        assertEquals(90.5 / 0.5, result.rangeKm, 0.001)
    }

    @Test fun clearRemovesCollectedHistory() {
        val estimator = RangeEstimator()
        (0..8).forEach { km -> estimator.add(sample(100.0 - km * 0.5, km.toDouble(), km)) }
        assertEquals(RangeEstimator.Source.MEASURED_1_KM, estimator.estimate(96.0, 180.0)?.source)
        estimator.clear()
        assertNull(estimator.estimate(96.0, 180.0))
    }
}
