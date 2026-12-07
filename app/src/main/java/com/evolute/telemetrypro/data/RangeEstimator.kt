package com.evolute.telemetrypro.data

import java.time.Instant

/**
 * Estimates driving range from measured SOC consumption at whole-kilometre
 * odometer checkpoints. The latest eight valid 1-km intervals form the
 * rolling window; the vehicle's stock range is used until that window is ready.
 */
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
    ) {
        /** Energy consumption derived from the same SOC rate used for the range estimate. */
        val consumptionKwhPer100Km: Double
            get() = BatteryConsumptionAnalyzer.BATTERY_CAPACITY_KWH * socPer100Km / 100.0
    }

    enum class Source { MEASURED_1_KM, OEM_FALLBACK }

    private data class CachedAnalysis(val averageSocPerKm: Double?)

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000
    private var cachedAnalysis: CachedAnalysis? = null

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite()) return
        if (sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0) return

        val last = samples.lastOrNull()
        if (last != null) {
            if (sample.capturedAtMillis <= last.capturedAtMillis) return

            // EVACONNECT can repeat the same vehicle-side snapshot on several
            // local polls. It is not a new measurement and must not add distance.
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

            if (last.online && sample.online) {
                val elapsed = sample.capturedAtMillis - last.capturedAtMillis
                val distance = sample.odometerKm - last.odometerKm
                // A large distance jump is accepted only after a telemetry outage.
                if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= TELEMETRY_GAP_MILLIS) return
                // Reject implausibly large drops; positive SOC jumps are retained
                // as boundary markers so charging while the app was closed is safe.
                if (sample.socPercent - last.socPercent < -MAX_SOC_DROP_PERCENT) return
            }
        }

        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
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

        val analysis = cachedAnalysis ?: analyzeHistory().also { cachedAnalysis = it }
        val averagePerKm = analysis.averageSocPerKm
            ?: return oemFallback(oemRangeKm)

        val range = remainingSocPercent / averagePerKm
        val consumptionPer100Km = averagePerKm * 100.0
        if (!range.isFinite() || range < 0.0 || !consumptionPer100Km.isFinite()) {
            return oemFallback(oemRangeKm)
        }

        return Estimate(
            rangeKm = range,
            socPer100Km = consumptionPer100Km,
            distanceWindowKm = MAX_VALID_INTERVALS.toDouble(),
            source = Source.MEASURED_1_KM
        )
    }

    private fun analyzeHistory(): CachedAnalysis {
        if (samples.size < 2) return CachedAnalysis(null)

        var baselineDistance = samples.first().odometerKm
        var baselineSoc = samples.first().socPercent
        var nextCheckpoint = baselineDistance + STEP_KM
        val validIntervals = mutableListOf<Double>()

        for (index in 1 until samples.size) {
            val previous = samples[index - 1]
            val current = samples[index]
            val distance = current.odometerKm - previous.odometerKm

            // Offline rows are explicit continuity breaks. Keep previously
            // measured intervals, but never interpolate across the outage.
            if (!previous.online || !current.online) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // Charging splits the unfinished interval but does not erase
            // previously validated 1-km measurements.
            if (previous.charging || current.charging) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // A long gap starts a fresh partial interval; the last eight valid
            // completed kilometre intervals remain available.
            if (current.capturedAtMillis - previous.capturedAtMillis > TELEMETRY_GAP_MILLIS) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // A meaningful SOC rise is a charge/regeneration/reset boundary.
            if (current.socPercent - previous.socPercent >= SOC_RISE_RESET_PERCENT) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            if (distance < -EPSILON) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            if (distance <= EPSILON) {
                // A SOC drop while stationary is not road consumption.
                // Restart the unfinished kilometre so it cannot contaminate
                // the next moving interval.
                if (current.socPercent < previous.socPercent - EPSILON) {
                    baselineDistance = current.odometerKm
                    baselineSoc = current.socPercent
                    nextCheckpoint = baselineDistance + STEP_KM
                }
                continue
            }

            while (nextCheckpoint <= current.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance).coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent +
                        (current.socPercent - previous.socPercent) * fraction
                    val consumed = baselineSoc - checkpointSoc

                    // Keep only genuine positive SOC drops. Invalid intervals
                    // are discarded rather than joined to later measurements.
                    if (consumed > EPSILON && consumed.isFinite() &&
                        baselineSoc in 0.0..100.0 && checkpointSoc in 0.0..100.0
                    ) {
                        validIntervals.add(consumed / STEP_KM)
                        if (validIntervals.size > MAX_VALID_INTERVALS) {
                            validIntervals.removeAt(0)
                        }
                    }
                    baselineDistance = nextCheckpoint
                    baselineSoc = checkpointSoc
                }
                nextCheckpoint += STEP_KM
            }
        }

        if (validIntervals.size < MAX_VALID_INTERVALS) return CachedAnalysis(null)
        val averagePerKm = validIntervals.average()
        return CachedAnalysis(averagePerKm.takeIf { it.isFinite() && it > EPSILON })
    }

    private fun oemFallback(oemRangeKm: Double?): Estimate? =
        oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }?.let {
            Estimate(it, Double.NaN, 0.0, Source.OEM_FALLBACK)
        }

    @Synchronized
    fun clear() {
        samples.clear()
        cachedAnalysis = null
    }

    companion object {
        private const val STEP_KM = 1.0
        private const val MAX_VALID_INTERVALS = 8
        private const val EPSILON = 0.0001
        private const val SOC_RISE_RESET_PERCENT = 0.2
        private const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        private const val MAX_SAMPLE_DISTANCE_KM = 5.0
        private const val MAX_SOC_DROP_PERCENT = 20.0
        @Volatile private var currentSessionStartedAtMillis: Long = System.currentTimeMillis()
        @JvmStatic fun beginSession(atMillis: Long = System.currentTimeMillis()) {
            currentSessionStartedAtMillis = atMillis
        }
    }
}
