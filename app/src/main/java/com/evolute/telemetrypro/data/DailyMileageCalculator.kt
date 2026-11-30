package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Reconstructs today's distance from consecutive odometer samples.
 *
 * The calendar day is taken only from EVACONNECT's carStateUpdatedAt value:
 * explicit offsets are preserved; UTC and Unix timestamps remain UTC. Phone
 * timezone is deliberately never used as a fallback.
 */
object DailyMileageCalculator {
    const val MAX_SAMPLE_GAP_MS = 90_000L
    const val MAX_PLAUSIBLE_INTERVAL_KM = 5.0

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
            .toList()
        val vehicleDates = samples.map { vehicleDate(it.vehicleUpdatedAt) }
        val today = vehicleDates.lastOrNull { it != null } ?: return null

        return samples.indices.drop(1).sumOf { index ->
            val previous = samples[index - 1]
            val current = samples[index]
            val elapsed = current.capturedAtMs - previous.capturedAtMs
            val delta = current.odometerKm - previous.odometerKm
            if (vehicleDates[index - 1] == today &&
                vehicleDates[index] == today &&
                previous.online && current.online &&
                !previous.charging && !current.charging &&
                elapsed in 1..MAX_SAMPLE_GAP_MS &&
                delta > 0.0 && delta <= MAX_PLAUSIBLE_INTERVAL_KM
            ) delta else 0.0
        }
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
