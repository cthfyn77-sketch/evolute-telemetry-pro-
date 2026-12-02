package com.evolute.telemetrypro.data

import java.time.LocalDate
import java.time.ZoneId

/**
 * Compatibility adapter for callers that still supply the legacy daily-mileage
 * sample shape. All accepted odometer intervals and day attribution are now
 * produced by TripHistoryAnalyzer, the project's canonical trip/odometer engine.
 */
object DailyMileageCalculator {
    const val MAX_SAMPLE_GAP_MS = TripHistoryAnalyzer.MAX_SAMPLE_GAP_MS
    const val MAX_PLAUSIBLE_SPEED_KMH = OdometerDistanceValidator.MAX_PLAUSIBLE_SPEED_KMH

    data class Sample(
        val capturedAtMs: Long,
        val vehicleUpdatedAt: String?,
        val odometerKm: Double,
        val online: Boolean,
        val charging: Boolean
    )

    fun distanceTodayKm(
        input: List<Sample>,
        nowMs: Long = input.maxOfOrNull { it.capturedAtMs } ?: System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): Double? {
        val samples = input.map {
            TripHistorySample(
                capturedAtMs = it.capturedAtMs,
                odometerKm = it.odometerKm,
                socPercent = 0.0,
                online = it.online,
                charging = it.charging
            )
        }
        return TripHistoryAnalyzer.analyze(samples, nowMs, zoneId).distanceTodayKm
    }

    /** Retained for parsing legacy EVACONNECT timestamps; day attribution is canonical now. */
    internal fun vehicleDate(raw: String?): LocalDate? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { epoch ->
            return runCatching {
                val millis = if (kotlin.math.abs(epoch) >= 100_000_000_000L) epoch else epoch * 1_000L
                java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            }.getOrNull()
        }
        runCatching { java.time.OffsetDateTime.parse(value).toLocalDate() }.getOrNull()?.let { return it }
        runCatching { java.time.Instant.parse(value).atZone(java.time.ZoneOffset.UTC).toLocalDate() }.getOrNull()?.let { return it }
        runCatching { java.time.LocalDateTime.parse(value).toLocalDate() }.getOrNull()?.let { return it }
        runCatching {
            java.time.LocalDateTime.parse(
                value,
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            ).toLocalDate()
        }.getOrNull()?.let { return it }
        return null
    }
}
