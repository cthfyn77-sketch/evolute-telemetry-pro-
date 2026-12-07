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
        val socSamples: List<SocSample>,
        val chargingTimeline: ChargingTimelineAnalyzer.Timeline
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
    private var cachedTripConsumption: TripConsumptionAnalyzer.Report? = null

    private var cachedChargingHistory: ChargingSessionAnalyzer.Report? = null
    private var cachedDrivingEfficiency: DrivingEfficiencyAnalyzer.Report? = null

    private fun timeBucket(nowMs: Long): Long = nowMs / REPORT_REFRESH_INTERVAL_MS

    /** Shared range calculation, hydrated incrementally from the same SQLite stream. */
    @Synchronized
    fun rangeEstimate(latest: TelemetrySnapshot?): RangeEstimator.Estimate? {
        // Range history is projected from the same normalized snapshot stream as
        // trips, charging and battery analytics; it no longer performs its own DB read.
        val samples = refreshSamples()
        val latestId = db.latestSampleId() ?: 0L
        if (latestId < rangeSamplesReadThroughId) {
            rangeEstimator.clear()
            rangeSamplesReadThroughId = 0L
            latestResolvedRangeSoc = null
        }
        if (latestId != rangeSamplesReadThroughId) {
            val newSamples = samples.filter { it.sampleId > rangeSamplesReadThroughId }
            val rangeSamples = newSamples.map {
                RangeEstimator.Sample(
                    odometerKm = it.odometerKm,
                    socPercent = it.socPercent,
                    capturedAtMillis = it.capturedAtMs,
                    charging = it.charging,
                    online = it.online,
                    apiUpdatedAt = it.apiUpdatedAt
                )
            }
            rangeSamples.forEach(rangeEstimator::add)
            if (rangeSamplesReadThroughId == 0L) {
                latestResolvedRangeSoc = RangeSocResolver.resolve(latest, rangeSamples)
            } else {
                rangeSamples.asReversed().firstOrNull {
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
            cachedTripConsumption = null
            cachedChargingHistory = null
            cachedDrivingEfficiency = null
            cachedTimeBucket = Long.MIN_VALUE
        }
        return cachedSamples
    }

    @Synchronized
    private fun batteryGraphData(sinceMs: Long): BatteryGraphData {
        val samples = refreshSamples()
        val latestId = db.latestSampleId() ?: 0L
        if (cachedBatteryGraph == null ||
            cachedBatteryGraphSinceMs != sinceMs ||
            cachedBatteryGraphLatestId != latestId
        ) {
            val measured = samples.filter {
                it.online && it.socPercent.isFinite() && it.socPercent in 0.0..100.0 &&
                    it.capturedAtMs >= sinceMs
            }
            val pointCount = minOf(measured.size, MAX_SOC_GRAPH_POINTS)
            val targetIndices = if (pointCount == measured.size || pointCount < 2) null else
                (0 until pointCount).map { index ->
                    (index.toLong() * (measured.size - 1L) / (pointCount - 1L)).toInt()
                }.toHashSet()
            val socPoints = ArrayList<SocSample>(pointCount)
            var previousAt: Long? = null
            var gapSincePreviousPlotted = false
            measured.forEachIndexed { index, sample ->
                if (previousAt != null && sample.capturedAtMs - previousAt!! > SOC_CONTINUITY_GAP_MS) {
                    gapSincePreviousPlotted = true
                }
                if (targetIndices == null || index in targetIndices) {
                    socPoints += SocSample(
                        capturedAtMs = sample.capturedAtMs,
                        soc = sample.socPercent,
                        odometer = sample.odometerKm,
                        online = sample.online,
                        ready = sample.ready,
                        charging = sample.charging,
                        batteryTemp = db.batteryTemperatureFromRawJson(sample.rawSensorsJson),
                        gapBefore = gapSincePreviousPlotted
                    )
                    gapSincePreviousPlotted = false
                }
                previousAt = sample.capturedAtMs
            }
            val history = measured.map {
                BatteryHistorySample(
                    capturedAt = java.time.Instant.ofEpochMilli(it.capturedAtMs).toString(),
                    soc = it.socPercent,
                    odometer = it.odometerKm,
                    sensorsJson = it.rawSensorsJson
                )
            }
            cachedBatteryGraph = BatteryGraphData(
                history = BatteryHistoryAnalyzer.analyze(history),
                socSamples = socPoints,
                chargingTimeline = ChargingTimelineAnalyzer.analyze(socPoints)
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
    fun chargingTimeline(sinceMs: Long): ChargingTimelineAnalyzer.Timeline =
        batteryGraphData(sinceMs).chargingTimeline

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
            cachedTripConsumption = null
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
        val samples = refreshSamples()
        val bucket = timeBucket(nowMs)
        if (cachedTripBatteryComparison == null || cachedTimeBucket != bucket) {
            val tripReport = tripHistory(nowMs)
            val batterySamples = cachedTripBatterySamples ?: samples.map {
                TripBatterySample(
                    capturedAtMs = it.capturedAtMs,
                    socPercent = it.socPercent,
                    online = it.online,
                    charging = it.charging,
                    sensorsJson = it.rawSensorsJson
                )
            }.also { cachedTripBatterySamples = it }
            cachedTripBatteryComparison = TripBatteryComparisonAnalyzer.analyze(
                tripReport.trips,
                batterySamples
            )
            cachedTimeBucket = bucket
        }
        return cachedTripBatteryComparison!!
    }

    @Synchronized
    fun tripConsumption(nowMs: Long = System.currentTimeMillis()): TripConsumptionAnalyzer.Report {
        val bucket = timeBucket(nowMs)
        if (cachedTripConsumption == null || cachedTimeBucket != bucket) {
            val trips = tripHistory(nowMs)
            val consumption = batteryConsumption(nowMs)
            cachedTripConsumption = TripConsumptionAnalyzer.analyze(
                tripReport = trips,
                batteryGraphPoints = consumption.historyPoints,
                currentTripGraphPoints = consumption.currentTripPoints
            )
            cachedTimeBucket = bucket
        }
        return cachedTripConsumption!!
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
        const val MAX_SOC_GRAPH_POINTS = 1500
        const val SOC_CONTINUITY_GAP_MS = 90_000L
    }
}
