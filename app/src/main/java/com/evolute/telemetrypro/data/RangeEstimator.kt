package com.evolute.telemetrypro.data

import java.time.Instant

/** Range forecast from the shared three-observation SOC-change model. */
class RangeEstimator {
    data class Sample(
        val odometerKm: Double,
        val socPercent: Double,
        val capturedAtMillis: Long,
        val charging: Boolean = false,
        val online: Boolean = true,
        val apiUpdatedAt: String? = null
    )

    data class Estimate(
        val rangeKm: Double,
        val socPer100Km: Double,
        val distanceWindowKm: Double,
        val source: Source
    )

    enum class Source { DEFAULT_BASELINE, BLENDED_SOC_EFFICIENCY, MEASURED_SOC_EFFICIENCY }

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000

    private data class CachedAnalysis(
        val kmPerSocPercent: Double,
        val socPer100Km: Double,
        val distanceWindowKm: Double,
        val source: Source
    )

    private var cachedAnalysis: CachedAnalysis? = null

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite()) return
        if (sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0) return
        val last = samples.lastOrNull()
        if (last != null && sample.capturedAtMillis <= last.capturedAtMillis) return

        // EVACONNECT may return the same vehicle snapshot on consecutive polls.
        if (sample.online && !sample.apiUpdatedAt.isNullOrBlank()) {
            val previousOnline = samples.asReversed().firstOrNull { it.online }
            val previousUpdate = previousOnline?.apiUpdatedAt
            if (previousUpdate == sample.apiUpdatedAt) return
            val previousInstant = previousUpdate?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val currentInstant = runCatching { Instant.parse(sample.apiUpdatedAt) }.getOrNull()
            if (previousInstant != null && currentInstant != null &&
                !currentInstant.isAfter(previousInstant)
            ) return
        }

        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
        // The analyzed interval window changes only when a new sample is accepted.
        // Keep it across frequent UI refreshes instead of replaying the full history.
        cachedAnalysis = null
    }

    @Suppress("UNUSED_PARAMETER")
    @Synchronized
    fun estimate(
        remainingSocPercent: Double,
        oemRangeKm: Double?,
        sessionStartedAtMillis: Long = currentSessionStartedAtMillis
    ): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null

        val analysis = cachedAnalysis ?: run {
            val history = SocConsumptionEngine.analyze(samples.map {
                SocConsumptionEngine.Sample(
                    capturedAtMs = it.capturedAtMillis,
                    odometerKm = it.odometerKm,
                    socPercent = it.socPercent,
                    online = it.online,
                    charging = it.charging
                )
            })
            val window = SocEfficiencyWindow()
            history.intervals.forEach { window.add(it.distanceKm, it.socDropPercent) }
            val state = window.state()
            val source = when {
                state.measuredObservations == 0 -> Source.DEFAULT_BASELINE
                state.usesInitialBaseline -> Source.BLENDED_SOC_EFFICIENCY
                else -> Source.MEASURED_SOC_EFFICIENCY
            }
            CachedAnalysis(
                kmPerSocPercent = state.kmPerSocPercent,
                socPer100Km = 100.0 / state.kmPerSocPercent,
                distanceWindowKm = history.intervals.takeLast(SocEfficiencyWindow.WINDOW_SIZE)
                    .sumOf { it.distanceKm },
                source = source
            ).also { cachedAnalysis = it }
        }
        return Estimate(
            rangeKm = remainingSocPercent * analysis.kmPerSocPercent,
            socPer100Km = analysis.socPer100Km,
            distanceWindowKm = analysis.distanceWindowKm,
            source = analysis.source
        )
    }

    @Synchronized
    fun clear() {
        samples.clear()
        cachedAnalysis = null
    }

    companion object {
        @Volatile private var currentSessionStartedAtMillis: Long = System.currentTimeMillis()
        @JvmStatic fun beginSession(atMillis: Long = System.currentTimeMillis()) {
            currentSessionStartedAtMillis = atMillis
        }
    }
}
