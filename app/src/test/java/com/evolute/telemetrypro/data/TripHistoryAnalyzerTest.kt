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
            add(sample(last.capturedAtMs + 1L, last.odometerKm, last.socPercent,
                ignitionOn = false, parked = true))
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
        speed: Double? = null,
        ignitionOn: Boolean = !charging,
        parked: Boolean = charging
    ) = TripHistorySample(t, odo, soc, online, charging, speedKmh = speed,
        ignitionOn = ignitionOn, parked = parked)

    @Test fun buildsTripFromObservedOdometerIncrements() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.2, 89.0),
            sample(61_000, 10.5, 88.0)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
        assertEquals(2.0, report.trips.single().socUsedPercent, 0.0001)
        assertEquals(60_001L, report.trips.single().observedDurationMs)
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
            sample(91_000, 1.5)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
    }

    @Test fun stationaryPauseUnder15MinutesKeepsTripOpen() {
        val movementAt = 31_000L
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1_000, 1.0),
            sample(movementAt, 1.2),
            sample(movementAt + 14 * 60_000L, 1.2),
            sample(movementAt + 14 * 60_000L + 30_000L, 1.5)
        ))
        assertEquals(1, report.trips.size)
        assertFalse(report.trips.single().completed)
        assertTrue(report.completedTrips.isEmpty())
    }

    @Test fun stationaryPauseDoesNotEndTripWhileIgnitionRemainsOnAndNotParked() {
        val movementAt = 31_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(movementAt, 1.5),
            sample(movementAt + TripHistoryAnalyzer.STATIONARY_END_MS, 1.5),
            sample(movementAt + TripHistoryAnalyzer.STATIONARY_END_MS + 30_000L, 2.0)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(1.0, report.trips.single().distanceKm, 0.0001)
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
        val chargeStartedAt = 961_001L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.5),
            sample(61_000, 1.5, ignitionOn = false, parked = true),
            sample(chargeStartedAt, 1.5, charging = true),
            sample(chargeStartedAt + 30_000L, 1.5, charging = true),
            sample(chargeStartedAt + 60_000L, 2.0),
            sample(chargeStartedAt + 90_000L, 2.0)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.0, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.5, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun noMovementFor10MinutesAfterChargeEndsClosesTrip() {
        val chargeEndedAt = 91_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.5),
            sample(61_000, 1.5, charging = true),
            sample(chargeEndedAt, 1.5),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS, 1.5),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS + 30_000L, 2.0)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.5, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.5, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun movementMoreThan10MinutesAfterChargeStartsNewTrip() {
        val chargeEndedAt = 91_000L
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.5),
            sample(61_000, 1.5, charging = true),
            sample(chargeEndedAt, 1.5),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS, 1.5),
            sample(chargeEndedAt + TripHistoryAnalyzer.CHARGE_RESUME_WINDOW_MS + 30_000L, 2.0)
        ))
        assertEquals(2, report.trips.size)
        assertEquals(0.5, report.trips[0].distanceKm, 0.0001)
        assertEquals(0.5, report.trips[1].distanceKm, 0.0001)
    }

    @Test fun chargingOdometerChangesAreNotAddedToRoadDistance() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 1.0),
            sample(31_000, 1.3),
            sample(61_000, 1.3, charging = true),
            sample(91_000, 5.0, charging = true),
            sample(121_000, 5.0),
            sample(151_000, 5.2)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
    }

    @Test fun odometerRollbackAndImplausibleJumpDoNotEndCurrentTripOrAddDistance() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0),
            sample(31_000, 10.3),
            sample(61_000, 9.0),
            sample(91_000, 20.0),
            sample(121_000, 20.2)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
        assertEquals(2, report.ignoredOdometerJumps)
    }

    @Test fun tripStillExistsWhenSocIsUnavailable() {
        val report = analyzeCompleted(listOf(
            sample(1_000, 10.0, Double.NaN),
            sample(31_000, 10.2, Double.NaN),
            sample(61_000, 10.5, Double.NaN)
        ))
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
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
            sample(start + 3 * 60_000, 10.5),
            sample(start + 18 * 60_000, 10.5)
        ), nowMs = start + 19 * 60_000, zoneId = zone)
        assertEquals(1, report.dailySummaries.size)
        assertEquals(java.time.LocalDate.of(2026, 11, 26), report.dailySummaries.single().date)
        assertEquals(0.5, report.dailySummaries.single().totalDistanceKm, 0.0001)
    }

    @Test fun tripHistoryDerivesAverageSpeedFromDistanceAndObservedDuration() {
        val start = 1_000L
        val report = analyzeCompleted(listOf(
            sample(start, 100.0, 80.0, speed = 40.0),
            sample(start + 60_000L, 101.0, 79.0, speed = 50.0),
            sample(start + 120_000L, 102.0, 78.0, speed = 45.0)
        ))
        val trip = report.trips.single()
        assertEquals(60.0, trip.averageSpeedKmh!!, 0.01)
        assertTrue(trip.chartPoints.isNotEmpty())
        assertTrue(trip.chartPoints.all { it.consumptionKwhPer100Km == null })
        assertEquals(1, report.dailySummaries.single().tripCount)
        assertEquals(60.0, report.dailySummaries.single().averageSpeedKmh!!, 0.01)
    }

    @Test fun speedChartCalculatesOneValueForEveryCompletedKilometre() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0, speed = 0.0),
            sample(31_000L, 10.5, speed = 250.0),
            sample(61_000L, 11.0, speed = 0.0),
            sample(91_000L, 11.5, speed = 250.0),
            sample(121_000L, 12.0, speed = 0.0)
        )).trips.single()

        assertEquals(listOf(0.0, 60.0, 60.0), trip.chartPoints.mapNotNull { it.speedKmh })
        assertEquals(0.0, trip.chartPoints.first { it.speedKmh != null }.distanceKm!!, 0.0001)
        assertEquals(60.0, trip.averageSpeedKmh!!, 0.01)
    }

    @Test fun perKilometreSpeedIncludesShortStopsBetweenKilometreMarks() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0),
            sample(31_000L, 10.5),
            sample(61_000L, 10.5),
            sample(91_000L, 10.5),
            sample(121_000L, 10.5),
            sample(151_000L, 11.0)
        )).trips.single()

        assertEquals(24.0, trip.chartPoints.last { it.speedKmh != null }.speedKmh!!, 0.0001)
    }

    @Test fun telemetryGapUsesAggregateOdometerAndTimeDeltaForPerKilometreSpeed() {
        val trip = analyzeCompleted(listOf(
            sample(1_000L, 10.0),
            sample(31_000L, 10.5),
            sample(300_000L, 11.0),
            sample(330_000L, 11.5),
            sample(360_000L, 12.0)
        )).trips.single()

        assertTrue(trip.chartPoints.any { it.breakBeforeSpeed })
        assertEquals(listOf(0.0, 1.0, 2.0), trip.chartPoints.mapNotNull { it.distanceKm })
        assertEquals(listOf(0.0, 3_600_000.0 / 299_000.0, 60.0),
            trip.chartPoints.mapNotNull { it.speedKmh })
    }

    @Test fun averageSpeedUsesOdometerDistanceDividedByElapsedTripTime() {
        val report = analyzeCompleted(listOf(
            sample(1_000L, 100.0),
            sample(61_000L, 101.0),
            sample(181_000L, 101.0),
            sample(301_000L, 102.0)
        ))
        val trip = report.trips.single()

        assertEquals(2.0, trip.distanceKm, 0.0001)
        assertEquals(300_001L, trip.observedDurationMs)
        assertEquals(24.0, trip.averageSpeedKmh!!, 0.01)
        assertEquals(24.0, report.dailySummaries.single().averageSpeedKmh!!, 0.01)
    }

    @Test fun incompleteCurrentTripIsNotIncludedInCompletedTripCount() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.2, 89.0),
            sample(61_000, 10.5, 88.0)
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

    @Test fun persistedLifecycleRecordsRemainSeparateAndOwnTripBoundaries() {
        val samples = listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.5, 89.5),
            sample(61_000, 11.0, 89.0),
            sample(120_000, 20.0, 80.0),
            sample(150_000, 21.0, 79.5),
            sample(180_000, 22.0, 79.0)
        )
        val persisted = listOf(
            com.evolute.core.contracts.TripRecord(
                "trip-1", java.time.Instant.ofEpochMilli(1_000),
                java.time.Instant.ofEpochMilli(61_000), 10.0, 11.0, 90.0, 89.0, "COMPLETED"
            ),
            com.evolute.core.contracts.TripRecord(
                "trip-2", java.time.Instant.ofEpochMilli(120_000),
                java.time.Instant.ofEpochMilli(180_000), 20.0, 22.0, 80.0, 79.0, "COMPLETED"
            )
        )

        val report = TripHistoryAnalyzer.analyze(
            samples, nowMs = 200_000, persistedTrips = persisted
        )

        assertEquals(2, report.trips.size)
        assertEquals("trip-2", report.trips[0].tripId)
        assertEquals("trip-1", report.trips[1].tripId)
        assertEquals(120_000L, report.trips[0].startedAtMs)
        assertEquals(22.0, report.trips[0].endOdometerKm, 0.001)
        assertEquals(2.0, report.trips[0].distanceKm, 0.001)
        assertEquals(0.52, report.trips[0].energyConsumedKwh!!, 0.001)
        assertEquals(1_000L, report.trips[1].startedAtMs)
        assertEquals(1.0, report.trips[1].distanceKm, 0.001)
        assertEquals(0.52, report.trips[1].energyConsumedKwh!!, 0.001)
    }


    @Test fun persistedTripsMergeOnlyAcrossQualifyingCablePause() {
        val samples = listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.5, 89.5),
            sample(61_000, 11.0, 89.0),
            sample(900_000, 11.0, 80.0),
            sample(930_000, 11.5, 79.5),
            sample(960_000, 12.0, 79.0)
        )
        val persisted = listOf(
            com.evolute.core.contracts.TripRecord(
                "trip-before-charge", java.time.Instant.ofEpochMilli(1_000),
                java.time.Instant.ofEpochMilli(61_000), 10.0, 11.0, 90.0, 89.0, "COMPLETED"
            ),
            com.evolute.core.contracts.TripRecord(
                "trip-after-charge", java.time.Instant.ofEpochMilli(900_000),
                java.time.Instant.ofEpochMilli(960_000), 11.0, 12.0, 80.0, 79.0, "COMPLETED"
            )
        )
        val charging = listOf(
            com.evolute.core.contracts.ChargingSessionRecord(
                "charge-between",
                java.time.Instant.ofEpochMilli(300_000),
                java.time.Instant.ofEpochMilli(600_000),
                java.time.Instant.ofEpochMilli(360_000),
                java.time.Instant.ofEpochMilli(540_000),
                "COMPLETED"
            )
        )

        val report = TripHistoryAnalyzer.analyze(
            samples, nowMs = 1_000_000, persistedTrips = persisted,
            persistedChargingSessions = charging
        )

        assertEquals(1, report.trips.size)
        val trip = report.trips.single()
        assertEquals(1_000L, trip.startedAtMs)
        assertEquals(960_000L, trip.endedAtMs)
        assertEquals(2.0, trip.distanceKm, 0.001)
        assertEquals(2.0, trip.socUsedPercent, 0.001)
        assertEquals(1.04, trip.energyConsumedKwh!!, 0.001)
        assertTrue(trip.completed)
    }


    @Test
    fun persistedTripsDoNotMergeWhenIgnitionResumesButNoMovementOccurs() {
        val samples = listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.5, 89.5),
            sample(61_000, 11.0, 89.0),
            sample(900_000, 11.0, 80.0),
            sample(930_000, 11.0, 80.0),
            sample(960_000, 11.0, 80.0)
        )
        val persisted = listOf(
            com.evolute.core.contracts.TripRecord(
                "trip-before-charge", java.time.Instant.ofEpochMilli(1_000),
                java.time.Instant.ofEpochMilli(61_000), 10.0, 11.0, 90.0, 89.0, "COMPLETED"
            ),
            com.evolute.core.contracts.TripRecord(
                "trip-after-charge", java.time.Instant.ofEpochMilli(900_000),
                java.time.Instant.ofEpochMilli(960_000), 11.0, 11.0, 80.0, 80.0, "COMPLETED"
            )
        )
        val charging = listOf(
            com.evolute.core.contracts.ChargingSessionRecord(
                "charge-between",
                java.time.Instant.ofEpochMilli(300_000),
                java.time.Instant.ofEpochMilli(600_000),
                java.time.Instant.ofEpochMilli(360_000),
                java.time.Instant.ofEpochMilli(540_000),
                "COMPLETED"
            )
        )

        val report = TripHistoryAnalyzer.analyze(
            samples, nowMs = 1_000_000, persistedTrips = persisted,
            persistedChargingSessions = charging
        )

        assertEquals(2, report.trips.size)
    }

    @Test
    fun persistedTripsDoNotMergeWhenMovementBeginsMoreThanTenMinutesAfterUnplugging() {
        val samples = listOf(
            sample(1_000, 10.0, 90.0),
            sample(31_000, 10.5, 89.5),
            sample(61_000, 11.0, 89.0),
            sample(900_000, 11.0, 80.0),
            sample(1_230_000, 11.5, 79.5),
            sample(1_260_000, 12.0, 79.0)
        )
        val persisted = listOf(
            com.evolute.core.contracts.TripRecord(
                "trip-before-charge", java.time.Instant.ofEpochMilli(1_000),
                java.time.Instant.ofEpochMilli(61_000), 10.0, 11.0, 90.0, 89.0, "COMPLETED"
            ),
            com.evolute.core.contracts.TripRecord(
                "trip-after-charge", java.time.Instant.ofEpochMilli(900_000),
                java.time.Instant.ofEpochMilli(1_260_000), 11.0, 12.0, 80.0, 79.0, "COMPLETED"
            )
        )
        val charging = listOf(
            com.evolute.core.contracts.ChargingSessionRecord(
                "charge-between",
                java.time.Instant.ofEpochMilli(300_000),
                java.time.Instant.ofEpochMilli(600_000),
                java.time.Instant.ofEpochMilli(360_000),
                java.time.Instant.ofEpochMilli(540_000),
                "COMPLETED"
            )
        )

        val report = TripHistoryAnalyzer.analyze(
            samples, nowMs = 1_300_000, persistedTrips = persisted,
            persistedChargingSessions = charging
        )

        assertEquals(2, report.trips.size)
    }

}
