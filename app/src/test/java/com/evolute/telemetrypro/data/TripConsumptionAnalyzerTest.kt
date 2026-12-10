package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TripConsumptionAnalyzerTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private fun trip(
        start: Long,
        end: Long,
        distance: Double,
        consumptionKwhPer100Km: Double? = 20.0
    ) = TripHistoryAnalyzer.Trip(
        startedAtMs = start,
        endedAtMs = end,
        startOdometerKm = 100.0,
        endOdometerKm = 100.0 + distance,
        distanceKm = distance,
        startSocPercent = 80.0,
        endSocPercent = 70.0,
        efficiencyDistanceKm = distance,
        efficiencySocConsumedPercent = consumptionKwhPer100Km?.let {
            it * distance / BatteryConsumptionAnalyzer.BATTERY_CAPACITY_KWH
        } ?: 0.0,
        efficiencyIntervalCount = if (consumptionKwhPer100Km == null) 0 else 1,
        chartPoints = listOf(
            TripHistoryAnalyzer.TripChartPoint(start + 1_000L, null, 30.0, distanceKm = 1.0),
            TripHistoryAnalyzer.TripChartPoint(end - 1_000L, null, 40.0, distanceKm = 3.0)
        )
    )
    private fun graph(at: Long, value: Double, gapBefore: Boolean = false, distanceKm: Double = 0.0) =
        BatteryConsumptionAnalyzer.Point(distanceKm, value, at, gapBefore)

    private fun report(vararg trips: TripHistoryAnalyzer.Trip) =
        TripHistoryAnalyzer.Report(
            trips = trips.toList(),
            excludedGaps = 0,
            ignoredOdometerJumps = 0,
            sampleCount = 0,
            distanceTodayKm = 0.0,
            distanceSinceLastChargeKm = null
        )

    @Test fun tripSummaryUsesWholeTripSocMetricWhileChartKeepsRollingMeasurements() {
        val trip = trip(1_000L, 10_000L, 4.0, 30.0)
        val result = TripConsumptionAnalyzer.analyze(
            report(trip),
            listOf(
                graph(500L, 99.0),
                graph(2_000L, 20.0),
                graph(5_000L, 30.0),
                graph(11_000L, 99.0)
            ),
            zone
        )
        val summary = result.completedTrips.single()
        assertEquals(30.0, summary.averageConsumptionKwhPer100Km!!, 0.0001)
        assertEquals(3, summary.chartPoints.size)
        assertEquals(20.0, summary.chartPoints[0].consumptionKwhPer100Km!!, 0.0001)
        assertEquals(30.0, summary.chartPoints[1].consumptionKwhPer100Km!!, 0.0001)
        assertNull(summary.chartPoints[2].consumptionKwhPer100Km)
    }

    @Test fun batteryGraphGapIsKeptAsBreakInCombinedTripChart() {
        val trip = trip(1_000L, 10_000L, 4.0)
        val result = TripConsumptionAnalyzer.analyze(
            report(trip),
            listOf(graph(2_000L, 20.0), graph(8_000L, 30.0, gapBefore = true)),
            zone
        )
        val points = result.completedTrips.single().chartPoints
        assertTrue(points.any { it.breakBeforeConsumption })
        assertTrue(points.filter { it.breakBeforeConsumption }.all { !it.breakBeforeSpeed })
        assertEquals(2, points.count { it.consumptionKwhPer100Km != null })
    }

    @Test fun dailyAverageIsWeightedByAcceptedSocEnergyAndDistance() {
        val start = LocalDate.of(2026, 12, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val first = trip(start + 1_000L, start + 10_000L, 3.0, 10.0)
        val second = trip(start + 20_000L, start + 30_000L, 5.0, 30.0)
        val result = TripConsumptionAnalyzer.analyze(
            report(first, second),
            listOf(
                graph(start + 2_000L, 10.0),
                graph(start + 3_000L, 20.0),
                graph(start + 21_000L, 30.0)
            ),
            zone
        )
        val day = result.dailySummaries.single()
        assertEquals(2, day.tripCount)
        assertEquals(22.5, day.averageConsumptionKwhPer100Km!!, 0.0001)
        assertEquals(4.0, day.averageDistanceKm, 0.0001)
    }

    @Test fun weekAndMonthPeriodAveragesUseWholeBatteryGraphWindow() {
        val points = listOf(
            graph(1_000L, 10.0),
            graph(2_000L, 20.0),
            graph(3_000L, 30.0)
        )
        assertEquals(25.0, TripConsumptionAnalyzer.averageForPeriod(points, 2_000L, 3_000L)!!, 0.0001)
        assertEquals(20.0, TripConsumptionAnalyzer.averageForPeriod(points, 1_000L, 3_000L)!!, 0.0001)
        assertNull(TripConsumptionAnalyzer.averageForPeriod(points, 4_000L, 5_000L))
    }

    @Test fun currentTripSummaryJoinsLiveBatteryConsumptionAndPerKilometreSpeed() {
        val current = trip(1_000L, 10_000L, 2.0, 24.0).copy(completed = false)
        val currentGraph = listOf(
            BatteryConsumptionAnalyzer.Point(0.0, 20.0, 1_000L, estimated = true),
            BatteryConsumptionAnalyzer.Point(1.0, 24.0, 5_000L)
        )

        val result = TripConsumptionAnalyzer.analyze(
            report(current),
            emptyList(),
            zone,
            currentTripGraphPoints = currentGraph
        )

        assertTrue(result.completedTrips.isEmpty())
        val summary = result.currentTrip!!
        assertEquals(2, summary.chartPoints.count { it.consumptionKwhPer100Km != null })
        assertEquals(2, summary.chartPoints.count { it.speedKmh != null })
        assertEquals(24.0, summary.averageConsumptionKwhPer100Km!!, 0.0001)
        assertEquals(listOf(0.0, 1.0), summary.chartPoints
            .filter { it.consumptionKwhPer100Km != null }
            .map { it.distanceKm!! })
        assertEquals(1.0, summary.chartPoints.first { it.speedKmh != null }.distanceKm!!, 0.0001)
    }

    @Test fun completedTripConsumptionDistanceIsRelativeToTripStart() {
        val trip = trip(10_000L, 20_000L, 4.0)
        val tripReport = TripHistoryAnalyzer.Report(
            trips = listOf(trip),
            excludedGaps = 0,
            ignoredOdometerJumps = 0,
            sampleCount = 0,
            distanceTodayKm = 0.0,
            distanceSinceLastChargeKm = null,
            odometerIntervals = listOf(
                TripHistoryAnalyzer.OdometerInterval(1_000L, 10_000L, 10.0),
                TripHistoryAnalyzer.OdometerInterval(10_000L, 15_000L, 2.0),
                TripHistoryAnalyzer.OdometerInterval(15_000L, 20_000L, 2.0)
            )
        )
        val result = TripConsumptionAnalyzer.analyze(
            tripReport,
            listOf(
                graph(12_000L, 18.0, distanceKm = 12.0),
                graph(18_000L, 22.0, distanceKm = 14.0)
            ),
            zone
        )

        val consumptionPoints = result.completedTrips.single().chartPoints
            .filter { it.consumptionKwhPer100Km != null }
        assertEquals(listOf(2.0, 4.0), consumptionPoints.map { it.distanceKm!! })
    }

    @Test fun initialDashedEstimateIsNotReportedAsMeasuredTripConsumption() {
        val current = trip(1_000L, 10_000L, 1.0, null).copy(completed = false)
        val result = TripConsumptionAnalyzer.analyze(
            report(current),
            emptyList(),
            zone,
            currentTripGraphPoints = listOf(
                BatteryConsumptionAnalyzer.Point(0.0, 52.0 / 3.5, 1_000L, estimated = true)
            )
        )
        assertNull(result.currentTrip!!.averageConsumptionKwhPer100Km)
    }

}
