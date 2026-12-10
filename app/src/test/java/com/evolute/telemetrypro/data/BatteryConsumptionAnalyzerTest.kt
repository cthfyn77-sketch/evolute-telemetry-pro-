package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BatteryConsumptionAnalyzerTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val dayStart = LocalDate.of(2026, 12, 1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun sample(minute: Long, odo: Double, soc: Double, online: Boolean = true,
        charging: Boolean = false) =
        TripHistorySample(dayStart + minute * 120_000L, odo, soc, online, charging, null,
            ignitionOn = !charging, parked = charging)

    @Test fun usesThreeObservationSmoothingAnd52KwhCapacity() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        val expected = 52.0 / 2.0
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(expected, report.todayKwhPer100Km!!, 0.0001)
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
        assertEquals(1, report.tripPoints.size)
    }

    @Test fun afterThreeRealObservationsAllMetricsUseOnlyThoseThree() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0),
                sample(3, 104.0, 78.0), sample(4, 108.0, 76.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(26.0, report.todayKwhPer100Km!!, 0.0001)
        assertEquals(8.0, report.totalDistanceKm, 0.0001)
        assertEquals(3, report.tripPoints.size)
    }

    @Test fun socRiseWithoutMileageChangesBaselineButPreservesEarlierConsumption() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0),
                sample(3, 102.0, 80.0), sample(4, 104.0, 79.0), sample(5, 106.0, 78.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(6.0, report.totalDistanceKm, 0.0001)
        assertEquals(3, report.tripPoints.size)
        assertTrue(report.sinceChargePoints.isEmpty())
        assertEquals(null, report.sinceChargeKwhPer100Km)

    }

    @Test fun socRiseWithMileageExcludesTheIntervalAndResetsTheBaseline() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0),
                sample(3, 104.0, 80.0), sample(4, 106.0, 79.0), sample(5, 108.0, 78.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        val expected = 52.0 / 2.0
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(8.0, report.totalDistanceKm, 0.0001)
        assertEquals(3, report.tripPoints.size)
        assertTrue(!report.tripPoints.first().gapBefore)
        assertTrue(report.tripPoints[1].gapBefore)
    }

    @Test fun multiPercentSocChangeUsesFullDeltaAsOneObservation() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 104.0, 78.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        val expected = 52.0 / 2.0
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(4.0, report.totalDistanceKm, 0.0001)
    }

    @Test fun parkedSocDropIsExcludedFromConsumption() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 100.0, 79.0), sample(3, 102.0, 78.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        val expected = 52.0 / 2.0
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(2.0, report.totalDistanceKm, 0.0001)
    }

    @Test fun telemetryGapWithFlatOrFallingSocKeepsFullDistanceAndResetsBaseline() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 101.0, 80.0, online = false),
                sample(10, 102.0, 79.0), sample(11, 104.0, 78.0)),
            nowMs = dayStart + 30 * 60_000L, zoneId = zone
        )
        val expected = 52.0 / 2.0
        assertEquals(expected, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(4.0, report.totalDistanceKm, 0.0001)
        assertEquals(4.0, report.todayDistanceKm, 0.0001)
        assertEquals(2, report.tripPoints.size)
        assertEquals(2.0, report.tripPoints[0].distanceKm, 0.0001)
        assertEquals(4.0, report.tripPoints[1].distanceKm, 0.0001)
        assertTrue(report.tripPoints[0].gapBefore)
        assertTrue(!report.tripPoints[1].gapBefore)
    }

    @Test fun chargeBoundaryResetsSinceChargeWindowWithoutErasingAllTimeHistory() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 102.0, 79.0),
                sample(3, 102.0, 90.0, charging = true), sample(4, 102.0, 90.0),
                sample(5, 104.0, 89.0), sample(6, 106.0, 88.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        assertEquals(6.0, report.totalDistanceKm, 0.0001)
        assertEquals(2, report.tripPoints.size)
        assertEquals(2, report.sinceChargePoints.size)
        assertEquals(3, report.historyPoints.size)
        assertTrue(report.historyPoints.first().capturedAtMs < report.sinceChargePoints.first().capturedAtMs)
        assertEquals(26.0, report.sinceChargeKwhPer100Km!!, 0.0001)
        assertEquals(26.0, report.averageKwhPer100Km!!, 0.0001)
        assertEquals(4.0, report.sinceChargeDistanceKm!!, 0.0001)
    }

    @Test fun batteryTabTripSeriesContainsOnlyMeasuredSocEfficiencyPoints() {
        val samples = listOf(
            TripHistorySample(dayStart, 100.0, 80.0, true, ignitionOn = true, parked = false),
            TripHistorySample(dayStart + 60_000L, 100.5, 80.0, true, ignitionOn = true, parked = false),
            TripHistorySample(dayStart + 120_000L, 101.0, 79.0, true, ignitionOn = true, parked = false),
            TripHistorySample(dayStart + 180_000L, 102.0, 78.0, true, ignitionOn = true, parked = false),
            TripHistorySample(dayStart + 240_000L, 103.0, 77.0, true, ignitionOn = true, parked = false)
        )
        val report = BatteryConsumptionAnalyzer.analyze(samples, dayStart + 10 * 60_000L, zone)
        assertEquals(4, report.currentTripPoints.size)
        assertEquals(0.0, report.currentTripPoints.first().distanceKm, 0.0001)
        assertEquals(52.0 / 3.5, report.currentTripPoints.first().consumptionKwhPer100Km, 0.0001)
        assertTrue(report.currentTripPoints[0].estimated)
        assertEquals(1.0, report.currentTripPoints[1].distanceKm, 0.0001)
        assertEquals(52.0, report.currentTripPoints[1].consumptionKwhPer100Km, 0.0001)
        assertTrue(report.currentTripPoints[1].estimated)
        assertTrue(report.currentTripPoints[2].estimated)
        assertTrue(!report.currentTripPoints[3].estimated)
        assertEquals(3.0, report.currentTripPoints.last().distanceKm, 0.0001)
        assertTrue(report.historyPoints.size + 1 >= report.currentTripPoints.size)
    }

    @Test fun tripGraphFinalValueMatchesWholeTripWeightedConsumptionNotMeanOfRatios() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                TripHistorySample(dayStart, 100.0, 80.0, true, ignitionOn = true, parked = false),
                // First SOC event: 1 km / 1% = 1 km per SOC percent.
                TripHistorySample(dayStart + 60_000L, 101.0, 79.0, true, ignitionOn = true, parked = false),
                // Second SOC event: 7 km / 3% = 2.333... km per SOC percent.
                // Whole-trip weighted ratio is 8 km / 4% = 2 km per SOC percent = 26 kWh/100 km.
                TripHistorySample(dayStart + 5 * 60_000L, 108.0, 76.0, true, ignitionOn = true, parked = false)
            ),
            nowMs = dayStart + 6 * 60_000L,
            zoneId = zone
        )

        assertEquals(26.0, report.currentTripPoints.last().consumptionKwhPer100Km, 0.0001)
        assertEquals(8.0, report.currentTripPoints.last().distanceKm, 0.0001)
        assertTrue(!report.currentTripPoints.last().estimated)
    }

    @Test fun liveTripStartsAtZeroAndUsesCoreBaselineBeforeFirstSocMeasurement() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                TripHistorySample(dayStart, 100.0, 80.0, true, ignitionOn = true, parked = false),
                TripHistorySample(dayStart + 60_000L, 101.0, 80.0, true, ignitionOn = true, parked = false)
            ),
            nowMs = dayStart + 2 * 60_000L,
            zoneId = zone
        )
        assertEquals(2, report.currentTripPoints.size)
        assertEquals(0.0, report.currentTripPoints.first().distanceKm, 0.0001)
        assertEquals(1.0, report.currentTripPoints.last().distanceKm, 0.0001)
        assertEquals(52.0 / 3.5, report.currentTripPoints.first().consumptionKwhPer100Km, 0.0001)
        assertTrue(report.currentTripPoints.all { it.estimated })
        assertEquals(null, report.averageKwhPer100Km)
    }

    @Test fun efficiencyWindowHasNoSyntheticBaselineAfterReset() {
        val window = SocEfficiencyWindow()
        repeat(3) { window.add(1.0, 1.0) }
        assertEquals(3, window.state().measuredObservations)
        window.reset()
        assertEquals(null, window.state().kmPerSocPercent)
        assertEquals(0, window.state().measuredObservations)
    }

    @Test fun socDropAcceptsSubKilometreOdometerDistance() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(sample(1, 100.0, 80.0), sample(2, 100.5, 79.0), sample(3, 101.0, 79.0)),
            nowMs = dayStart + 10 * 60_000L, zoneId = zone
        )
        assertEquals(1, report.historyPoints.size)
        assertEquals(0.5, report.historyPoints.single().distanceKm, 0.0001)
        assertEquals(104.0, report.historyPoints.single().consumptionKwhPer100Km, 0.0001)
    }

    @Test fun consumptionMeasurementDoesNotDependOnElapsedTime() {
        val report = BatteryConsumptionAnalyzer.analyze(
            listOf(
                TripHistorySample(dayStart, 100.0, 80.0, true, ignitionOn = true, parked = false),
                TripHistorySample(dayStart + 24L * 60L * 60L * 1000L, 102.0, 79.0, true, ignitionOn = true, parked = false)
            ),
            nowMs = dayStart + 24L * 60L * 60L * 1000L,
            zoneId = zone
        )

        assertEquals(1, report.historyPoints.size)
        assertEquals(2.0, report.historyPoints.single().distanceKm, 0.0001)
        assertEquals(26.0, report.historyPoints.single().consumptionKwhPer100Km, 0.0001)
    }

    @Test fun completedTripGraphStaysVisibleAndNextTripStartsWithoutSyntheticBaseline() {
        val firstTripStart = dayStart
        val firstTripSamples = listOf(
            TripHistorySample(firstTripStart, 100.0, 80.0, true, ignitionOn = true, parked = false),
            TripHistorySample(firstTripStart + 60_000L, 102.0, 79.0, true, ignitionOn = true, parked = false),
            TripHistorySample(firstTripStart + 3 * 60_000L, 104.0, 79.0, true, ignitionOn = true, parked = false),
            TripHistorySample(firstTripStart + 18 * 60_000L, 104.0, 79.0, true, ignitionOn = true, parked = false),
            TripHistorySample(firstTripStart + 18 * 60_000L + 1L, 104.0, 79.0, true, ignitionOn = false, parked = true)
        )
        val completedReport = BatteryConsumptionAnalyzer.analyze(
            firstTripSamples, firstTripStart + 19 * 60_000L, zone
        )
        assertEquals(3, completedReport.currentTripPoints.size)
        assertTrue(completedReport.currentTripPoints.first().estimated)
        assertEquals(0.0, completedReport.currentTripPoints.first().distanceKm, 0.0001)
        assertEquals(2.0, completedReport.currentTripPoints[1].distanceKm, 0.0001)
        assertEquals(4.0, completedReport.currentTripPoints.last().distanceKm, 0.0001)
        assertEquals(26.0, completedReport.currentTripPoints.last().consumptionKwhPer100Km, 0.0001)

        val nextTripSamples = firstTripSamples + listOf(
            TripHistorySample(firstTripStart + 19 * 60_000L, 105.0, 79.0, true, ignitionOn = true, parked = false),
            TripHistorySample(firstTripStart + 20 * 60_000L, 106.0, 78.0, true, ignitionOn = true, parked = false)
        )
        val nextTripReport = BatteryConsumptionAnalyzer.analyze(
            nextTripSamples, firstTripStart + 21 * 60_000L, zone
        )
        assertEquals(2, nextTripReport.currentTripPoints.size)
        assertEquals(0.0, nextTripReport.currentTripPoints.first().distanceKm, 0.0001)
        assertTrue(nextTripReport.currentTripPoints.first().estimated)
        assertEquals(1.0, nextTripReport.currentTripPoints.last().distanceKm, 0.0001)
        assertEquals(52.0, nextTripReport.currentTripPoints.last().consumptionKwhPer100Km, 0.0001)
        assertEquals(52.0, nextTripReport.historyPoints.last().consumptionKwhPer100Km, 0.0001)
    }
}
