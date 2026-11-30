package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Converts EVACONNECT carStateUpdatedAt into a stable timeline value.
 *
 * Explicit offsets are honored. A timestamp without an offset is treated as
 * a floating vehicle wall-clock value encoded against UTC, so its calendar
 * date/time is preserved and the phone's time zone is never consulted.
 */
object TelemetryTimestamp {
    data class Parsed(val epochMillis: Long, val zoneId: String)

    fun parse(raw: String?): Parsed? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        value.toLongOrNull()?.let { numeric ->
            return runCatching {
                when {
                    kotlin.math.abs(numeric) >= 1_000_000_000_000L ->
                        Parsed(numeric, ZoneOffset.UTC.id)
                    kotlin.math.abs(numeric) >= 1_000_000_000L ->
                        Parsed(Math.multiplyExact(numeric, 1_000L), ZoneOffset.UTC.id)
                    else -> null
                }
            }.getOrNull()
        }

        val normalized = value.replace(' ', 'T')
        runCatching { Instant.parse(normalized) }.getOrNull()?.let {
            return Parsed(it.toEpochMilli(), ZoneOffset.UTC.id)
        }
        runCatching { OffsetDateTime.parse(normalized).let { Parsed(it.toInstant().toEpochMilli(), it.offset.id) } }
            .getOrNull()?.let { return it }

        val local = runCatching {
            LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        }.getOrNull() ?: return null
        return runCatching {
            Parsed(local.toInstant(ZoneOffset.UTC).toEpochMilli(), ZoneOffset.UTC.id)
        }.getOrNull()
    }

    fun epochMillis(raw: String?, fallbackMillis: Long): Long =
        parse(raw)?.epochMillis ?: fallbackMillis
}
