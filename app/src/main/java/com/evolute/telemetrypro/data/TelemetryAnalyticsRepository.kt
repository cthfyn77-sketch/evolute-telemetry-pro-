package com.evolute.telemetrypro.data

/**
 * Shared in-memory analytics cache for all screens that use trip telemetry.
 *
 * A persisted sample-count change invalidates the normalized trip history once.
 * Reports are then derived from that same list and shared by the dashboard,
 * battery, trips, charging and efficiency screens.
 */
class TelemetryAnalyticsRepository(private val db: SnapshotDb) {
    data class HomeMetrics(
        val homeConsumption: HomeConsumptionAnalyzer.Result,
        val dailyMileageKm: Double?,
        val distanceSinceLastChargeKm: Double?
    )

    private var cachedSampleCount = -1L
    private var cachedSamples: List<TripHistorySample> = emptyList()
    private var cachedTripBatterySamples: List<TripBatterySample>? = null

    private var cachedTimeBucket = Long.MIN_VALUE
    private var cachedTripHistory: TripHistoryAnalyzer.Report? = null
    private var cachedHomeMetrics: HomeMetrics? = null
    private var cachedBatteryConsumption: BatteryConsumptionAnalyzer.Report? = null
    private var cachedTripBatteryComparison: TripBatteryComparisonAnalyzer.Report? = null

    private var cachedChargingHistory: ChargingSessionAnalyzer.Report? = null
    private var cachedDrivingEfficiency: DrivingEfficiencyAnalyzer.Report? = null

    private fun timeBucket(nowMs: Long): Long = nowMs / REPORT_REFRESH_INTERVAL_MS

    @Synchronized
    private fun refreshSamples(): List<TripHistorySample> {
        val count = db.count()
        if (count != cachedSampleCount) {
            // tripHistorySamples parses the small set of state/speed sensors.
            // Keep this normalized list shared instead of parsing the same JSON
            // independently for every screen.
            cachedSamples = db.tripHistorySamples()
            cachedSampleCount = count
            cachedTripBatterySamples = null
            cachedTripHistory = null
            cachedHomeMetrics = null
            cachedBatteryConsumption = null
            cachedTripBatteryComparison = null
            cachedChargingHistory = null
            cachedDrivingEfficiency = null
            cachedTimeBucket = Long.MIN_VALUE
        }
        return cachedSamples
    }

    @Synchronized
    fun tripHistory(nowMs: Long = System.currentTimeMillis()): TripHistoryAnalyzer.Report {
        val samples = refreshSamples()
        val bucket = timeBucket(nowMs)
        if (cachedTripHistory == null || cachedTimeBucket != bucket) {
            cachedTripHistory = TripHistoryAnalyzer.analyze(samples, nowMs)
            cachedTimeBucket = bucket
            cachedHomeMetrics = null
            cachedBatteryConsumption = null
            cachedTripBatteryComparison = null
        }
        return cachedTripHistory!!
    }

    @Synchronized
    fun homeMetrics(nowMs: Long = System.currentTimeMillis()): HomeMetrics {
        val samples = refreshSamples()
        val bucket = timeBucket(nowMs)
        if (cachedHomeMetrics == null || cachedTimeBucket != bucket) {
            val tripReport = tripHistory(nowMs)
            val mileage = HomeMileageAnalyzer.analyze(samples, nowMs)
            val drivingState = TripHistoryAnalyzer.currentDrivingState(samples, nowMs)
            cachedHomeMetrics = HomeMetrics(
                homeConsumption = HomeConsumptionAnalyzer.analyze(tripReport.trips, drivingState),
                dailyMileageKm = mileage.dailyMileageKm,
                distanceSinceLastChargeKm = mileage.distanceSinceLastChargeKm
            )
            cachedTimeBucket = bucket
        }
        return cachedHomeMetrics!!
    }

    @Synchronized
    fun batteryConsumption(nowMs: Long = System.currentTimeMillis()): BatteryConsumptionAnalyzer.Report {
        val samples = refreshSamples()
        val bucket = timeBucket(nowMs)
        if (cachedBatteryConsumption == null || cachedTimeBucket != bucket) {
            val tripReport = tripHistory(nowMs)
            cachedBatteryConsumption = BatteryConsumptionAnalyzer.analyze(
                input = samples,
                nowMs = nowMs,
                tripReportOverride = tripReport
            )
            cachedTimeBucket = bucket
        }
        return cachedBatteryConsumption!!
    }

    @Synchronized
    fun tripBatteryComparison(nowMs: Long = System.currentTimeMillis()): TripBatteryComparisonAnalyzer.Report {
        refreshSamples()
        val bucket = timeBucket(nowMs)
        if (cachedTripBatteryComparison == null || cachedTimeBucket != bucket) {
            val tripReport = tripHistory(nowMs)
            val batterySamples = cachedTripBatterySamples ?: db.tripBatterySamples().also {
                cachedTripBatterySamples = it
            }
            cachedTripBatteryComparison = TripBatteryComparisonAnalyzer.analyze(
                tripReport.trips,
                batterySamples
            )
            cachedTimeBucket = bucket
        }
        return cachedTripBatteryComparison!!
    }

    @Synchronized
    fun chargingHistory(): ChargingSessionAnalyzer.Report {
        val samples = refreshSamples()
        if (cachedChargingHistory == null) {
            cachedChargingHistory = ChargingSessionAnalyzer.analyze(samples)
        }
        return cachedChargingHistory!!
    }

    @Synchronized
    fun drivingEfficiency(): DrivingEfficiencyAnalyzer.Report {
        val samples = refreshSamples()
        if (cachedDrivingEfficiency == null) {
            cachedDrivingEfficiency = DrivingEfficiencyAnalyzer.analyze(samples)
        }
        return cachedDrivingEfficiency!!
    }

    private companion object {
        const val REPORT_REFRESH_INTERVAL_MS = 15_000L
    }
}
