package com.evolute.telemetrypro.data

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeMileageAnalyzerTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val dayStart = LocalDate.of(2026, 12, 1)
        .atStartOfDay(zone).toInstant().toEpochMilli()

    private fun sample(
        offsetMs: Long,
        odometer: Double,
        online: Boolean = true,
        charging: Boolean = false
    ) = TripHistorySample(
        capturedAtMs = dayStart + offsetMs,
        odometerKm = odometer,
        socPercent = 70.0,
        online = online,
        charging = charging
    )

    @Test
    fun dailyMileageUsesFirstOnlineOdometerReadingOfCurrentMoscowDay() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(-30_000L, 100.0),
                sample(30_000L, 100.6),
                sample(60_000L, 101.2)
            ),
            nowMs = dayStart + 60_000L,
            zoneId = zone
        )

        assertEquals(0.6, report.dailyMileageKm!!, 0.0001)
    }

    @Test
    fun dailyMileageIsZeroUntilTheFirstOnlineReadingOfTheNewDay() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(sample(-30_000L, 100.0)),
            nowMs = dayStart + 20 * 60_000L,
            zoneId = zone
        )

        assertEquals(0.0, report.dailyMileageKm!!, 0.0001)
    }

    @Test
    fun firstAvailableReadingAfterOvernightDowntimeBecomesDailyBaseline() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(-31 * 60_000L, 100.0),
                sample(10 * 60_000L, 101.0),
                sample(11 * 60_000L, 101.5)
            ),
            nowMs = dayStart + 11 * 60_000L,
            zoneId = zone
        )

        assertEquals(0.5, report.dailyMileageKm!!, 0.0001)
    }

    @Test
    fun dailyMileageCountsRoadDistanceOnBothSidesOfChargingSession() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(-30_000L, 10.0),
                sample(30_000L, 10.5),
                sample(60_000L, 10.7),
                sample(90_000L, 10.7, charging = true),
                sample(120_000L, 25.0, charging = true),
                sample(130_000L, 25.0),
                sample(160_000L, 25.5)
            ),
            nowMs = dayStart + 160_000L,
            zoneId = zone
        )

        assertEquals(0.7, report.dailyMileageKm!!, 0.0001)
    }

    @Test
    fun distanceSinceChargeStartsAtLastChargingOdometerAfterCableRemoval() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(16 * 60_000L, 100.0, charging = true),
                sample(16 * 60_000L + 15_000L, 100.0),
                sample(17 * 60_000L, 100.5),
                sample(18 * 60_000L, 101.0)
            ),
            nowMs = dayStart + 18 * 60_000L,
            zoneId = zone
        )

        assertEquals(1.0, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun cableRemovalAfterMoreThanThirtyMinutesDoesNotCreateAnUntrustedAnchor() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(32 * 60_000L, 101.0),
                sample(33 * 60_000L, 101.5)
            ),
            nowMs = dayStart + 33 * 60_000L,
            zoneId = zone
        )

        assertNull(report.distanceSinceLastChargeKm)
    }

    @Test
    fun activeChargeDoesNotResetPreviousDistanceUntilCableIsRemoved() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(2 * 60_000L, 100.0),
                sample(3 * 60_000L, 100.5),
                sample(4 * 60_000L, 101.0),
                sample(5 * 60_000L, 101.0, charging = true),
                sample(6 * 60_000L, 101.0, charging = true)
            ),
            nowMs = dayStart + 6 * 60_000L,
            zoneId = zone
        )

        assertEquals(1.0, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun recalculationFromPersistedSamplesProducesSameValueAfterRestart() {
        val samples = listOf(
            sample(1_000L, 50.0, charging = true),
            sample(2 * 60_000L, 50.0),
            sample(3 * 60_000L, 50.4),
            sample(4 * 60_000L, 50.8)
        )

        val first = HomeMileageAnalyzer.analyze(
            samples, dayStart + 4 * 60_000L, zone
        )
        val afterRestart = HomeMileageAnalyzer.analyze(
            samples.toList(), dayStart + 4 * 60_000L, zone
        )

        assertEquals(first.distanceSinceLastChargeKm!!, afterRestart.distanceSinceLastChargeKm!!, 0.0)
    }

    @Test
    fun distanceSinceChargeExcludesOdometerChangeAtCableRemovalBoundary() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(10 * 60_000L, 100.0, charging = true),
                sample(11 * 60_000L, 100.8),
                sample(12 * 60_000L, 101.3)
            ),
            nowMs = dayStart + 12 * 60_000L,
            zoneId = zone
        )
        assertEquals(0.5, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun plausibleLongOnlineIntervalIsCountedAndCountingContinues() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(2 * 60_000L, 100.0),
                sample(10 * 60_000L, 110.0),
                sample(11 * 60_000L, 110.5)
            ),
            nowMs = dayStart + 11 * 60_000L,
            zoneId = zone
        )
        assertEquals(10.5, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun intervalLongerThanThirtyMinutesIsExcludedAndCountingResumes() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(2 * 60_000L, 100.0),
                sample(40 * 60_000L, 110.0),
                sample(41 * 60_000L, 110.5)
            ),
            nowMs = dayStart + 41 * 60_000L,
            zoneId = zone
        )
        assertEquals(0.5, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun sameTimestampChargingAndUnplugSamplesAreBothPreserved() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(1_000L, 100.0, charging = false),
                sample(61_000L, 100.5)
            ),
            nowMs = dayStart + 61_000L,
            zoneId = zone
        )
        assertEquals(0.5, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun dailyMileageRejectsStalePreMidnightBaselineAcrossLongGap() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(-2 * 60_000L, 100.0),
                sample(2 * 60_000L, 101.0)
            ),
            nowMs = dayStart + 2 * 60_000L,
            zoneId = zone
        )
        assertEquals(0.0, report.dailyMileageKm!!, 0.0001)
    }

    @Test
    fun plausibleOdometerDeltaAcrossSlowOnlineUpdatesIsCounted() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(2 * 60_000L, 100.0),
                sample(10 * 60_000L, 100.4),
                sample(11 * 60_000L, 100.9)
            ),
            nowMs = dayStart + 11 * 60_000L,
            zoneId = zone
        )

        assertEquals(0.9, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun explicitOfflineSampleBreaksMileageContinuity() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(2 * 60_000L, 100.0),
                sample(3 * 60_000L, 100.0, online = false),
                sample(10 * 60_000L, 105.0),
                sample(11 * 60_000L, 105.5)
            ),
            nowMs = dayStart + 11 * 60_000L,
            zoneId = zone
        )

        assertEquals(0.5, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun dailyAndSinceChargeMileageMatchWhenFirstTripFollowsMorningCharge() {
        val report = HomeMileageAnalyzer.analyze(
            listOf(
                sample(1_000L, 100.0, charging = true),
                sample(10 * 60_000L, 100.0, charging = true),
                // The cable-removal row is persisted at the same millisecond as the
                // final charging row and must still switch the analyzer to road mode.
                sample(10 * 60_000L, 100.0, charging = false),
                sample(11 * 60_000L, 100.5),
                sample(12 * 60_000L, 101.0)
            ),
            nowMs = dayStart + 12 * 60_000L,
            zoneId = zone
        )

        assertEquals(1.0, report.dailyMileageKm!!, 0.0001)
        assertEquals(1.0, report.distanceSinceLastChargeKm!!, 0.0001)
        assertEquals(report.dailyMileageKm!!, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test
    fun dailyMileageUsesCanonicalTripDistanceWhenSnapshotGapExceedsHomeWindow() {
        val trip = TripHistoryAnalyzer.Trip(
            startedAtMs = dayStart + 1_000L,
            endedAtMs = dayStart + 45 * 60_000L,
            startOdometerKm = 100.0,
            endOdometerKm = 113.0,
            distanceKm = 13.0,
            startSocPercent = 80.0,
            endSocPercent = 75.0,
            completed = true,
            distanceAvailable = true
        )

        assertEquals(
            13.0,
            HomeMileageAnalyzer.dailyMileageFromTrips(listOf(trip), dayStart + 46 * 60_000L, zone)!!,
            0.0001
        )
    }

    @Test
    fun bothMileageTilesAdvanceTogetherForEachAcceptedOdometerInterval() {
        val before = listOf(
            sample(1_000L, 100.0, charging = true),
            sample(2 * 60_000L, 100.0, charging = false),
            sample(3 * 60_000L, 100.5)
        )
        val after = before + sample(4 * 60_000L, 101.5)

        val first = HomeMileageAnalyzer.analyze(before, dayStart + 3 * 60_000L, zone)
        val second = HomeMileageAnalyzer.analyze(after, dayStart + 4 * 60_000L, zone)

        assertEquals(0.5, first.dailyMileageKm!!, 0.0001)
        assertEquals(0.5, first.distanceSinceLastChargeKm!!, 0.0001)
        assertEquals(1.5, second.dailyMileageKm!!, 0.0001)
        assertEquals(1.5, second.distanceSinceLastChargeKm!!, 0.0001)
    }

}
