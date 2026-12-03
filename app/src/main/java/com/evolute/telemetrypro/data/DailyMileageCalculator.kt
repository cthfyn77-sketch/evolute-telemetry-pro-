package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Reconstructs today's distance from odometer increments.
 *
 * Offline snapshots do not terminate continuity. Cable-connected intervals are
 * excluded; the first online snapshot after cable removal becomes a fresh baseline.
 * The calendar day is taken only from EVACONNECT's carStateUpdatedAt value:
 * explicit offsets are preserved; UTC and Unix timestamps remain UTC.
 */
object DailyMileageCalculator {
    /** Retained as a diagnostic threshold; a long gap is not by itself a boundary. */
    const val MAX_SAMPLE_GAP_MS = 90_000L
    const val MAX_PLAUSIBLE_INTERVAL_KM = 5.0
    private const val MAX_PLAUSIBLE_SPEED_KMH = 220.0

    data class Sample(
        val capturedAtMs: Long,
        val vehicleUpdatedAt: String?,
        val odometerKm: Double,
        val online: Boolean,
        val charging: Boolean
    )

    fun distanceTodayKm(input: List<Sample>): Double? {
        val samples = input.asSequence()
            .filter { it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        val dates = samples.map { vehicleDate(it.vehicleUpdatedAt) }
        val today = dates.lastOrNull { it != null } ?: return null

        var baseline: Pair<Sample, LocalDate?>? = null
        var chargingSinceBaseline = false
        var total = 0.0

        for (index in samples.indices) {
            val sample = samples[index]
            val sampleDate = dates[index]

            if (sample.charging) {
                if (sample.online) {
                    val previous = baseline
                    if (previous != null && !chargingSinceBaseline) {
                        total += acceptedDelta(previous.first, sample, previous.second, sampleDate, today)
                    }
                    baseline = sample to sampleDate
                }
                chargingSinceBaseline = true
                continue
            }
            if (!sample.online) continue

            val previous = baseline
            if (previous != null && (!chargingSinceBaseline || previous.first.charging)) {
                total += acceptedDelta(previous.first, sample, previous.second, sampleDate, today)
            }
            baseline = sample to sampleDate
            chargingSinceBaseline = false
        }
        return total
    }

    private fun acceptedDelta(
        previous: Sample,
        current: Sample,
        previousDate: LocalDate?,
        currentDate: LocalDate?,
        today: LocalDate
    ): Double {
        if (previousDate != today || currentDate != today) return 0.0
        val elapsed = current.capturedAtMs - previous.capturedAtMs
        val delta = current.odometerKm - previous.odometerKm
        if (elapsed <= 0L || delta <= 0.0) return 0.0
        val timeBasedLimit = elapsed / 3_600_000.0 * MAX_PLAUSIBLE_SPEED_KMH
        return delta.takeIf { it <= maxOf(MAX_PLAUSIBLE_INTERVAL_KM, timeBasedLimit) } ?: 0.0
    }

    internal fun vehicleDate(raw: String?): LocalDate? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { epoch ->
            return runCatching {
                val millis = if (kotlin.math.abs(epoch) >= 100_000_000_000L) epoch else epoch * 1_000L
                Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            }.getOrNull()
        }
        runCatching { OffsetDateTime.parse(value).toLocalDate() }.getOrNull()?.let { return it }
        runCatching { Instant.parse(value).atZone(java.time.ZoneOffset.UTC).toLocalDate() }.getOrNull()?.let { return it }
        runCatching { LocalDateTime.parse(value).toLocalDate() }.getOrNull()?.let { return it }
        runCatching {
            LocalDateTime.parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).toLocalDate()
        }.getOrNull()?.let { return it }
        return null
    }
}
