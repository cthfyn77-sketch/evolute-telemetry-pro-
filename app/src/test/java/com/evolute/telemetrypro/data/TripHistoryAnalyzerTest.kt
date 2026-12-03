package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripHistoryAnalyzerTest {
    private fun analyzeCompleted(
        input: List<TripHistorySample>,
        nowMs: Long? = null,
        zoneId: java.time.ZoneId = java.time.ZoneId.of("Europe/Moscow")
    ): TripHistoryAnalyzer.Report {
        val last = input.maxByOrNull { it.capturedAtMs } ?: return TripHistoryAnalyzer.analyze(input)
        val closed = buildList {
            addAll(input)
            for (offset in 60_000L..TripHistoryAnalyzer.STATIONARY_END_MS step 60_000L) {
                add(sample(last.capturedAtMs + offset, last.odometerKm, last.socPercent))
            }
        }
        return TripHistoryAnalyzer.analyze(
            closed,
            nowMs = nowMs ?: last.capturedAtMs + TripHistoryAnalyzer.STATIONARY_END_MS,
            zoneId = zoneId
        )
    }

    private fun sample(
        t: Long,
        odo: Double,
        soc: Double = 90.0,
        online: Boolean = true,
        charging: Boolean = false,
        speed: Double? = null
    ) = TripHistorySample(t, odo, soc, online, charging, speedKmh = speed)

    @Test fun buildsTripFromObservedOdometerIncrements() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.2, 89.0),
            sample(61_000, 10.5, 88.0)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
        assertEquals(0.0, report.trips.single().socUsedPercent, 0.0001)
        assertEquals(60_000L, report.trips.single().observedDurationMs)
    }

    @Test fun connectionGapDoesNotEndTripWhenOdometerIncreasesAfterReconnect() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0), sample(31_000, 10.2),
            sample(300_000, 14.0), sample(330_000, 14.2)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(4.2, report.trips.single().distanceKm, 0.0001)
        assertEquals(1, report.excludedGaps)
    }

    @Test fun offlineSamplesDoNotEndTripAndReconnectOdometerDeltaIsCounted() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(61_000, 1.3, online = false),
            sample(91_000, 1.4)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.4, report.trips.single().distanceKm, 0.0001)
    }

    @Test fun stationaryPauseUnder15MinutesKeepsTripOpen() {
        val movementAt = 31_000L
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1_000, 1.0),
            sample(movementAt, 1.2),
            sample(movementAt + 14 * 60_000L, 1.2),
            sample(movementAt + 14 * 60_000L + 30_000L, 1.4)
        ))
        assertEquals(1, report.trips.size)
        assertFalse(report.trips.single().completed)
        assertTrue(report.completedTrips.isEmpty())
    }

    @Test fun stationaryPauseOf15MinutesEndsTrip() {
        val movementAt = 31_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(movementAt, 1.2),
            sample(movementAt + TripHistoryAnalyzer.STATIONARY_END_MS, 1.2),
            sample(movementAt + TripHistoryAnalyzer.STATIONARY_END_MS + 30_000L, 1.4)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.2, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.2, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun chargingPauseResumedWithin10MinutesKeepsOneTrip() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(61_000, 1.2, charging = true),
            sample(91_000, 1.2, charging = true),
            sample(121_000, 1.2),
            sample(151_000, 1.4),
            sample(181_000, 1.6)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.6, report.trips.single().distanceKm, 0.0001)
    }

    @Test fun chargingDoesNotExtendTripAfter15MinutePreChargeStop() {
        val chargeStartedAt = 931_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(chargeStartedAt, 1.2, charging = true),
            sample(chargeStartedAt + 30_000L, 1.2),
            sample(chargeStartedAt + 60_000L, 1.4),
            sample(chargeStartedAt + 90_000L, 1.6)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.4, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.2, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun noMovementFor10MinutesAfterChargeEndsClosesTrip() {
        val chargeEndedAt = 91_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(61_000, 1.2, charging = true),
            sample(chargeEndedAt, 1.2),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS, 1.2),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS + 30_000L, 1.4)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.2, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.2, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun movementMoreThan10MinutesAfterChargeStartsNewTrip() {
        val chargeEndedAt = 91_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(61_000, 1.2, charging = true),
            sample(chargeEndedAt, 1.2),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS + 30_000L, 1.4)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.2, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.2, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun chargingOdometerChangesAreNotAddedToRoadDistance() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.2),
            sample(61_000, 1.2, charging = true),
            sample(91_000, 5.0, charging = true),
            sample(121_000, 5.0),
            sample(151_000, 5.2)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.4, report.trips.single().distanceKm, 0.0001)
    }

    @Test fun odometerRollbackAndImplausibleJumpDoNotEndCurrentTripOrAddDistance() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0),
            sample(31_000, 10.2),
            sample(61_000, 9.0),
            sample(91_000, 20.0),
            sample(121_000, 20.2)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.4, report.trips.single().distanceKm, 0.0001)
        assertEquals(1, report.ignoredOdometerJumps)
    }

    @Test fun tripStillExistsWhenSocIsUnavailable() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0, Double.NaN),
            sample(31_000, 10.2, Double.NaN),
            sample(61_000, 10.4, Double.NaN)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.4, report.trips.single().distanceKm, 0.0001)
        assertNull(report.trips.single().startSocPercent)
        assertNull(report.trips.single().endSocPercent)
    }

    @Test fun calculatesTripEfficiencyFromSharedSocEvents() {
        val trip = analyzeCompleted(listOf(
            sample(1_000, 100.0, 80.0),
            sample(61_000, 102.0, 79.0),
            sample(121_000, 104.0, 80.0),
            sample(181_000, 106.0, 78.0)
        )).trips.single()
        assertEquals(4.0, trip.efficiencyDistanceKm, 0.0001)
        assertEquals(3.0, trip.efficiencySocConsumedPercent, 0.0001)
        assertEquals(3.0, trip.socUsedPercent, 0.0001)
        assertEquals(66.6667, trip.socPer100Km!!, 0.001)
        assertEquals(2, trip.efficiencyIntervalCount)
    }

    @Test fun regenerativeSocGainDoesNotProduceNegativeConsumptionEstimate() {
        val trip = analyzeCompleted(listOf(
            sample(1_000, 100.0, 80.0),
            sample(61_000, 102.0, 81.0)
        )).trips.single()
        assertNull(trip.socPer100Km)
        assertNull(trip.kmPerSocPercent)
        assertEquals(0.0, trip.efficiencySocConsumedPercent, 0.0001)
    }

    @Test fun firstOdometerIncreaseAfterCableRemovalIsCounted() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0),
            sample(31_000, 11.0, charging = true),
            sample(61_000, 11.5),
            sample(91_000, 11.7)
        ), nowMs = 100_000)
        assertEquals(1, report.trips.size)
        assertEquals(1.7, report.trips.single().distanceKm, 0.0001)
        assertEquals(0.7, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test fun distanceSinceLastChargeIncludesResumedPartOfSameTrip() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0, charging = true),
            sample(31_000, 10.0),
            sample(61_000, 10.2),
            sample(91_000, 10.4)
        ), nowMs = 100_000)
        assertEquals(0.4, report.distanceSinceLastChargeKm!!, 0.0001)
    }

    @Test fun missingChargingMarkerDoesNotInventSinceChargeDistance() {
        val report = TripHistoryAnalyzer.analyze(
            listOf(sample(1_000, 1.0), sample(31_000, 1.2)),
            nowMs = 100_000
        )
        assertNull(report.distanceSinceLastChargeKm)
    }

    @Test fun distanceTodayUsesOdometerAcrossConnectionGap() {
        val zone = java.time.ZoneId.of("Europe/Moscow")
        val start = java.time.LocalDate.of(2026, 11, 27)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val report = analyzeCompleted(listOf(
            sample(start + 1_000, 1.0),
            sample(start + 31_000, 1.2),
            sample(start + 300_000, 1.5)
        ), nowMs = start + 330_000, zoneId = zone)
        assertEquals(0.5, report.distanceTodayKm, 0.0001)
    }

    @Test fun dailySummaryAttributesTripToItsStartDateEvenWhenItCrossesMidnight() {
        val zone = java.time.ZoneId.of("Europe/Moscow")
        fun at(day: Int, hour: Int, minute: Int) =
            java.time.LocalDate.of(2026, 11, day).atTime(hour, minute).atZone(zone)
                .toInstant().toEpochMilli()
        val start = at(26, 23, 58)
        val report = analyzeCompleted(listOf(
            sample(start, 10.0),
            sample(start + 60_000, 10.2),
            sample(start + 3 * 60_000, 10.4),
            sample(start + 18 * 60_000, 10.4)
        ), nowMs = start + 19 * 60_000, zoneId = zone)
        assertEquals(1, report.dailySummaries.size)
        assertEquals(java.time.LocalDate.of(2026, 11, 26), report.dailySummaries.single().date)
        assertEquals(0.4, report.dailySummaries.single().totalDistanceKm, 0.0001)
    }

    @Test fun tripHistoryDoesNotDeriveEnergyConsumptionFromSocDelta() {
        val start = 1_000L
        val report = analyzeCompleted(listOf(
            sample(start, 100.0, 80.0, speed = 40.0),
            sample(start + 60_000L, 101.0, 79.0, speed = 50.0),
            sample(start + 120_000L, 102.0, 78.0, speed = 45.0)
        ))
        val trip = report.trips.single()
        assertEquals(60.0, trip.averageSpeedKmh!!, 0.0001)
        assertEquals(listOf(40.0, 50.0, 45.0), trip.chartPoints.mapNotNull { it.speedKmh })
        assertTrue(trip.chartPoints.all { it.consumptionKwhPer100Km == null })
        assertEquals(1, report.dailySummaries.single().tripCount)
        assertEquals(60.0, report.dailySummaries.single().averageSpeedKmh!!, 0.0001)
    }

    @Test fun speedChartUsesVehicleSpeedSensorAtEachCapturedDistance() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0, speed = 0.0),
            sample(31_000L, 10.5, speed = 30.0),
            sample(61_000L, 11.0, speed = 45.0),
            sample(91_000L, 11.5, speed = 55.0)
        )).trips.single()

        assertEquals(listOf(0.0, 30.0, 45.0, 55.0),
            trip.chartPoints.mapNotNull { it.speedKmh })
        assertEquals(listOf(0.0, 0.5, 1.0, 1.5),
            trip.chartPoints.mapNotNull { it.distanceKm })
        assertEquals(60.0, trip.averageSpeedKmh!!, 0.0001)
    }
    @Test fun speedChartPreservesMeasuredZeroSpeedDuringStops() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0, speed = 25.0),
            sample(31_000L, 10.5, speed = 0.0),
            sample(61_000L, 10.5, speed = 0.0),
            sample(91_000L, 10.5, speed = 0.0),
            sample(121_000L, 11.0, speed = 40.0)
        )).trips.single()

        assertEquals(listOf(25.0, 0.0, 0.0, 0.0, 40.0),
            trip.chartPoints.mapNotNull { it.speedKmh })
        assertEquals(listOf(0.0, 0.5, 0.5, 0.5, 1.0),
            trip.chartPoints.mapNotNull { it.distanceKm })
    }
    @Test fun telemetryGapBreaksMeasuredSpeedLineAndKeepsOdometerDistance() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0, speed = 20.0),
            sample(31_000L, 10.5, speed = 30.0),
            sample(300_000L, 11.0, speed = 40.0),
            sample(330_000L, 11.5, speed = 50.0),
            sample(360_000L, 12.0, speed = 60.0)
        )).trips.single()

        assertEquals(listOf(0.0, 0.5, 1.0, 1.5, 2.0),
            trip.chartPoints.mapNotNull { it.distanceKm })
        assertEquals(listOf(false, false, true, false, false),
            trip.chartPoints.map { it.breakBeforeSpeed })
        assertEquals(listOf(20.0, 30.0, 40.0, 50.0, 60.0),
            trip.chartPoints.mapNotNull { it.speedKmh })
    }
    @Test fun missingSpeedSensorReadingBreaksLineInsteadOfInterpolating() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0, speed = 20.0),
            sample(31_000L, 10.5, speed = null),
            sample(61_000L, 11.0, speed = 40.0)
        )).trips.single()

        assertEquals(listOf(20.0, 40.0), trip.chartPoints.mapNotNull { it.speedKmh })
        assertTrue(trip.chartPoints.last().breakBeforeSpeed)
        assertEquals(listOf(0.0, 1.0), trip.chartPoints.mapNotNull { it.distanceKm })
    }

    @Test fun averageSpeedUsesDistanceDividedByFullTripDurationIncludingStops() {
        val report = analyzeCompleted(listOf(
            sample(1_000L, 100.0),
            sample(61_000L, 101.0),
            sample(181_000L, 101.0),
            sample(301_000L, 102.0)
        ))
        val trip = report.trips.single()

        assertEquals(2.0, trip.distanceKm, 0.0001)
        assertEquals(300_000L, trip.observedDurationMs)
        assertEquals(24.0, trip.averageSpeedKmh!!, 0.0001)
        assertEquals(24.0, report.dailySummaries.single().averageSpeedKmh!!, 0.0001)
    }

    @Test fun incompleteCurrentTripIsNotIncludedInCompletedTripCount() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.2, 89.0),
            sample(61_000, 10.4, 88.0)
        ))
        assertEquals(1, report.trips.size)
        assertFalse(report.trips.single().completed)
        assertTrue(report.completedTrips.isEmpty())
        assertTrue(report.dailySummaries.isEmpty())
    }

    @Test fun emptyHistoryDoesNotInventTrips() {
        val report = TripHistoryAnalyzer.analyze(emptyList())
        assertTrue(report.trips.isEmpty())
        assertEquals(0, report.sampleCount)
    }
}
