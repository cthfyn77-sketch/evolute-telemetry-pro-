package com.evolute.telemetrypro.data

import kotlin.math.abs

/**
 * Estimates driving range from measured SOC consumption at 1-km odometer
 * checkpoints. The latest 20 km form the rolling consumption window.
 * SOC lost while stationary is included in consumption without adding distance.
 */
class RangeEstimator {
    data class Sample(
        val odometerKm: Double,
        val socPercent: Double,
        val capturedAtMillis: Long,
        val charging: Boolean = false
    )

    data class Estimate(
        val rangeKm: Double,
        val socPer100Km: Double,
        val distanceWindowKm: Double,
        val source: Source
    )

    enum class Source { MEASURED_1_KM, OEM_FALLBACK }

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite()) return
        if (sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0) return

        val last = samples.lastOrNull()
        if (last != null) {
            if (sample.capturedAtMillis <= last.capturedAtMillis) return
            if (sample.odometerKm < last.odometerKm) return
            val elapsed = sample.capturedAtMillis - last.capturedAtMillis
            val distance = sample.odometerKm - last.odometerKm
            // A large distance jump is accepted only after a telemetry outage;
            // estimate() restarts the unfinished interval at this sample.
            if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= TELEMETRY_GAP_MILLIS) return
            if (abs(sample.socPercent - last.socPercent) > MAX_SOC_CHANGE_PERCENT) return
        }

        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
    }

    @Synchronized
    fun estimate(remainingSocPercent: Double, oemRangeKm: Double?): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null

        // A charging sample closes the previous discharge history.
        val lastCharge = samples.indexOfLast { it.charging }
        val segment = samples.drop(lastCharge + 1)
        if (segment.size < 2) return oemFallback(oemRangeKm)

        var baselineDistance = segment.first().odometerKm
        var baselineSoc = segment.first().socPercent
        var nextCheckpoint = baselineDistance + STEP_KM
        var pendingStationaryConsumption = 0.0
        val validIntervals = mutableListOf<Double>()

        for (index in 1 until segment.size) {
            val previous = segment[index - 1]
            val current = segment[index]
            val distance = current.odometerKm - previous.odometerKm

            // Do not infer consumption or distance across a telemetry outage.
            if (current.capturedAtMillis - previous.capturedAtMillis > TELEMETRY_GAP_MILLIS) {
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                pendingStationaryConsumption = 0.0
                continue
            }

            // A SOC rise indicates charging/regeneration or a sensor reset.
            if (current.socPercent - previous.socPercent >= SOC_RISE_RESET_PERCENT) {
                validIntervals.clear()
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                pendingStationaryConsumption = 0.0
                continue
            }

            if (distance < -EPSILON) {
                validIntervals.clear()
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                pendingStationaryConsumption = 0.0
                continue
            }

            // At a standstill, retain the SOC loss. If a measured kilometre
            // already exists, add the parked loss to its consumption; otherwise
            // carry it into the first completed kilometre. No distance is added.
            if (distance <= EPSILON) {
                val parkedLoss = previous.socPercent - current.socPercent
                if (parkedLoss > EPSILON) {
                    // Include any SOC already used in the unfinished kilometre
                    // as well as the additional loss observed while parked.
                    val sinceLastCheckpoint = (baselineSoc - previous.socPercent).coerceAtLeast(0.0)
                    val stationaryAndPartialLoss = sinceLastCheckpoint + parkedLoss
                    if (validIntervals.isNotEmpty()) {
                        val lastIndex = validIntervals.lastIndex
                        validIntervals[lastIndex] += stationaryAndPartialLoss
                    } else {
                        pendingStationaryConsumption += stationaryAndPartialLoss
                    }
                    baselineSoc = current.socPercent
                }
                continue
            }

            while (nextCheckpoint <= current.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance).coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent +
                        (current.socPercent - previous.socPercent) * fraction
                    val consumed = baselineSoc - checkpointSoc + pendingStationaryConsumption

                    if (consumed >= -EPSILON && consumed.isFinite() &&
                        baselineSoc in 0.0..100.0 && checkpointSoc in 0.0..100.0
                    ) {
                        // A zero-SOC-change kilometre is still a real sample
                        // and remains in the 20 km rolling window.
                        validIntervals.add(consumed.coerceAtLeast(0.0) / STEP_KM)
                        if (validIntervals.size > MAX_VALID_INTERVALS) {
                            validIntervals.removeAt(0)
                        }
                    }
                    pendingStationaryConsumption = 0.0
                    baselineDistance = nextCheckpoint
                    baselineSoc = checkpointSoc
                }
                nextCheckpoint += STEP_KM
            }
        }

        if (validIntervals.size < MAX_VALID_INTERVALS) return oemFallback(oemRangeKm)

        val averagePerKm = validIntervals.average()
        if (!averagePerKm.isFinite() || averagePerKm <= EPSILON) return oemFallback(oemRangeKm)

        val range = remainingSocPercent / averagePerKm
        val consumptionPer100Km = averagePerKm * 100.0
        if (!range.isFinite() || range < 0.0 || !consumptionPer100Km.isFinite()) {
            return oemFallback(oemRangeKm)
        }

        return Estimate(
            rangeKm = range,
            socPer100Km = consumptionPer100Km,
            distanceWindowKm = MAX_VALID_INTERVALS * STEP_KM,
            source = Source.MEASURED_1_KM
        )
    }

    private fun oemFallback(oemRangeKm: Double?): Estimate? =
        oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }?.let {
            Estimate(it, Double.NaN, 0.0, Source.OEM_FALLBACK)
        }

    @Synchronized
    fun clear() = samples.clear()

    private companion object {
        const val STEP_KM = 1.0
        const val MAX_VALID_INTERVALS = 20
        const val EPSILON = 0.0001
        const val SOC_RISE_RESET_PERCENT = 0.2
        const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        const val MAX_SAMPLE_DISTANCE_KM = 5.0
        const val MAX_SOC_CHANGE_PERCENT = 20.0
    }
}
