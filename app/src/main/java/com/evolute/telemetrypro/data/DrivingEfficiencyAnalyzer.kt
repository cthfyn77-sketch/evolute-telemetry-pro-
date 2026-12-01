package com.evolute.telemetrypro.data

/**
 * Driving efficiency from the same rolling eight-observation SOC window used
 * by RangeEstimator and BatteryConsumptionAnalyzer. A real outage is one
 * aggregate endpoint-to-endpoint observation, not a discarded period.
 */
object DrivingEfficiencyAnalyzer {
    const val MAX_SAMPLE_GAP_MS = 3 * 60_000L
    private const val MAX_NORMAL_INTERVAL_DISTANCE_KM = 5.0
    private const val MAX_GAP_INTERVAL_DISTANCE_KM = 300.0
    private const val MAX_NORMAL_SOC_DROP_PERCENT = 12.0
    private const val EPSILON = 0.0001

    data class Report(
        val distanceKm: Double,
        val socConsumedPercent: Double,
        val intervalCount: Int,
        val excludedIntervalCount: Int,
        val kmPerSocPercent: Double? = null
    ) {
        val socPer100Km: Double?
            get() = kmPerSocPercent?.takeIf { it > 0.0 }?.let { 100.0 / it }

        companion object {
            fun empty() = Report(0.0, 0.0, 0, 0, null)
        }
    }

    fun analyze(input: List<TripHistorySample>): Report {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 &&
                    it.socPercent.isFinite() && it.socPercent in 0.0..100.0
            }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()

        val latest = samples.lastOrNull()
        val initialRate = latest?.let { sample ->
            val stock = sample.stockRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
            if (stock != null && sample.socPercent > EPSILON) stock / sample.socPercent else null
        }
        val window = SocEfficiencyWindow(initialRate)

        var previousOnline: TripHistorySample? = null
        var sawOffline = false
        var sawChargingDuringGap = false
        var distanceTotal = 0.0
        var socUsedTotal = 0.0
        var valid = 0
        var excluded = 0

        for (sample in samples) {
            if (!sample.online) {
                sawOffline = true
                if (sample.charging) sawChargingDuringGap = true
                continue
            }

            val previous = previousOnline
            if (previous == null) {
                previousOnline = sample
                sawOffline = false
                sawChargingDuringGap = false
                continue
            }

            val elapsed = sample.capturedAtMs - previous.capturedAtMs
            val deltaKm = sample.odometerKm - previous.odometerKm
            val deltaSoc = previous.socPercent - sample.socPercent
            val gap = sawOffline || elapsed > MAX_SAMPLE_GAP_MS
            val charging = previous.charging || sample.charging || sawChargingDuringGap
            sawOffline = false
            sawChargingDuringGap = false

            if (charging) {
                excluded++
                previousOnline = sample
                continue
            }
            if (deltaKm < -EPSILON) {
                excluded++
                previousOnline = sample
                continue
            }
            if (deltaKm <= EPSILON) {
                // Stationary SOC increase is a charge boundary; parked drain
                // is not a driving-efficiency observation.
                if (deltaSoc < -EPSILON) excluded++
                previousOnline = sample
                continue
            }
            if (deltaKm > MAX_NORMAL_INTERVAL_DISTANCE_KM && !gap) {
                excluded++
                continue
            }
            if (deltaKm > MAX_GAP_INTERVAL_DISTANCE_KM) {
                excluded++
                previousOnline = sample
                continue
            }
            if (deltaSoc <= EPSILON ||
                (!gap && deltaSoc > MAX_NORMAL_SOC_DROP_PERCENT) ||
                (gap && deltaSoc > 100.0)
            ) {
                excluded++
                previousOnline = sample
                continue
            }

            window.add(deltaKm, deltaSoc)
            distanceTotal += deltaKm
            socUsedTotal += deltaSoc
            valid++
            previousOnline = sample
        }

        return Report(
            distanceKm = distanceTotal,
            socConsumedPercent = socUsedTotal,
            intervalCount = valid,
            excludedIntervalCount = excluded,
            kmPerSocPercent = window.state().kmPerSocPercent
        )
    }
}
