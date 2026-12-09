package com.evolute.telemetrypro.data

/** Driving efficiency from the shared SOC-change event stream and three-value window. */
object DrivingEfficiencyAnalyzer {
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
            fun empty() = Report(
                0.0, 0.0, 0, 0, null
            )
        }
    }

    fun analyze(input: List<TripHistorySample>): Report {
        val history = SocConsumptionEngine.analyze(
            input.map {
                SocConsumptionEngine.Sample(
                    it.capturedAtMs, it.odometerKm, it.socPercent, it.online, it.charging
                )
            },
            minimumIntervalDistanceKm = 0.0,
            ignoreElapsedTime = true
        )
        val window = SocEfficiencyWindow(seedWithDefault = false)
        var distanceTotal = 0.0
        var socUsedTotal = 0.0
        history.intervals.forEach { interval ->
            distanceTotal += interval.distanceKm
            socUsedTotal += interval.socDropPercent
            window.add(interval.distanceKm, interval.socDropPercent)
        }
        return Report(
            distanceTotal, socUsedTotal, history.intervals.size,
            history.excludedIntervalCount, window.state().kmPerSocPercent.takeIf { history.intervals.isNotEmpty() }
        )
    }
}
