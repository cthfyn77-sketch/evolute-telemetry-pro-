package com.evolute.telemetrypro.data

/**
 * Shared in-memory analytics cache for all screens that use trip telemetry.
 *
 * A persisted sample-count change invalidates the normalized trip history once.
 * Reports are then derived from that same list and shared by the dashboard,
 * battery, trips, charging and efficiency screens.
 */
internal class TelemetryAnalyticsRepository(private val db: SnapshotDb) {
    data class HomeMetrics(
        val homeConsumption: HomeConsumptionAnalyzer.Result,
        val dailyMileageKm: Double?,
        val distanceSinceLastChargeKm: Double?
    )

    private data class BatteryGraphData(
        val history: BatteryHistoryAnalyzer.Report,
        val socSamples: List<SocSample>
    )

    private var cachedBatteryGraphSinceMs: Long? = null
    private var cachedBatteryGraphLatestId = -1L
    private var cachedBatteryGraph: BatteryGraphData? = null

    private val rangeEstimator = RangeEstimator()
    private var rangeSamplesReadThroughId = 0L
    private var latestResolvedRangeSoc: Double? = null

    private var cachedLatestSampleId = 0L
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

    /** Shared range calculation, hydrated incrementally from the same SQLite stream. */
    @Synchronized
    fun rangeEstimate(latest: TelemetrySnapshot?): RangeEstimator.Estimate? {
        val latestId = db.latestSampleId() ?: 0L
        if (latestId != rangeSamplesReadThroughId) {
            val newSamples = if (rangeSamplesReadThroughId == 0L) {
                db.recentSamples()
            } else {
                db.recentSamplesAfterId(rangeSamplesReadThroughId)
            }
            newSamples.forEach(rangeEstimator::add)
            if (rangeSamplesReadThroughId == 0L) {
                latestResolvedRangeSoc = RangeSocResolver.resolve(latest, newSamples)
            } else {
                newSamples.asReversed().firstOrNull {
                    it.online && it.socPercent.isFinite() && it.socPercent in 0.0..100.0
                }?.let { latestResolvedRangeSoc = it.socPercent }
            }
            rangeSamplesReadThroughId = latestId
        }
        if (latest?.online == true && latest.soc.isFinite() && latest.soc in 0.0..100.0) {
            latestResolvedRangeSoc = latest.soc
        }
        val remainingSoc = latestResolvedRangeSoc ?: latest?.soc
        return remainingSoc?.let { rangeEstimator.estimate(it, latest?.stockRange) }
    }

    @Synchronized
    private fun refreshSamples(): List<TripHistorySample> {
        val latestId = db.latestSampleId() ?: 0L
        if (latestId != cachedLatestSampleId) {
            // Hydrate the bounded history once, then append only newly inserted
            // rows. Sensor JSON is normalized once and reused by every screen.
            cachedSamples = if (cachedLatestSampleId == 0L || latestId < cachedLatestSampleId) {
                db.tripHistorySamples()
            } else {
                (cachedSamples + db.tripHistorySamplesAfterId(cachedLatestSampleId))
                    .sortedWith(compareBy<TripHistorySample> { it.capturedAtMs }.thenBy { it.sampleId })
                    .takeLast(MAX_CACHED_TRIP_SAMPLES)
            }
            cachedLatestSampleId = latestId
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
    private fun batteryGraphData(sinceMs: Long): BatteryGraphData {
        val latestId = db.latestSampleId() ?: 0L
        if (cachedBatteryGraph == null ||
            cachedBatteryGraphSinceMs != sinceMs ||
            cachedBatteryGraphLatestId != latestId
        ) {
            val cutoff = sinceMs.takeIf { it > 0L }
            cachedBatteryGraph = BatteryGraphData(
                history = BatteryHistoryAnalyzer.analyze(db.batteryHistory(cutoff)),
                socSamples = db.recentSocSamples(sinceMs)
            )
            cachedBatteryGraphSinceMs = sinceMs
            cachedBatteryGraphLatestId = latestId
        }
        return cachedBatteryGraph!!
    }

    @Synchronized
    internal fun batteryHistory(sinceMs: Long): BatteryHistoryAnalyzer.Report =
        batteryGraphData(sinceMs).history

    @Synchronized
    fun socSamples(sinceMs: Long): List<SocSample> =
        batteryGraphData(sinceMs).socSamples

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
        const val MAX_CACHED_TRIP_SAMPLES = 20_000
    }
}
