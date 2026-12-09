package com.evolute.telemetrypro.data

import com.evolute.core.contracts.ChargingSessionRecord

/**
 * Projects durable cable-session records into charging history. Snapshot reconstruction
 * remains only as a migration fallback for historical sessions that have no durable record.
 * Cable insertion proves connection; measured SOC rise is required before energy transfer
 * timestamps or battery temperatures are reported.
 */
object ChargingSessionAnalyzer {
    /** Freshness threshold for the live charging badge; never closes a persisted cable session. */
    const val MAX_SAMPLE_GAP_MS = 90_000L

    enum class Status { CONNECTED, COMPLETED, INTERRUPTED }

    data class Session(
        val startedAtMs: Long,
        val endedAtMs: Long,
        val startSocPercent: Double?,
        val endSocPercent: Double?,
        val sampleCount: Int,
        val status: Status,
        val firstEnergyAtMs: Long? = null,
        val lastEnergyAtMs: Long? = null,
        val batteryTemperatureBeforeC: Double? = null,
        val batteryTemperatureAfterC: Double? = null
    ) {
        val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
        val socChangePercent: Double?
            get() = if (startSocPercent != null && endSocPercent != null) {
                endSocPercent - startSocPercent
            } else null
    }

    data class Report(
        val sessions: List<Session>,
        val sampleCount: Int
    ) {
        val completedCount: Int get() = sessions.count { it.status == Status.COMPLETED }
        val totalSocIncreasePercent: Double
            get() = sessions.filter { it.status == Status.COMPLETED }
                .sumOf { it.socChangePercent?.coerceAtLeast(0.0) ?: 0.0 }

        companion object {
            fun empty() = Report(emptyList(), 0)
        }
    }

    fun analyze(
        input: List<TripHistorySample>,
        persistedSessions: List<ChargingSessionRecord> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): Report {
        val samples = input.asSequence()
            .filter { it.capturedAtMs > 0L && it.socPercent.isFinite() && it.socPercent in 0.0..100.0 }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        if (persistedSessions.isEmpty()) return analyzeLegacy(samples)

        val durable = persistedSessions.sortedBy { it.cableConnectedAtUtc }.map { record ->
            val startAt = record.cableConnectedAtUtc.toEpochMilli()
            val endAt = record.cableDisconnectedAtUtc?.toEpochMilli() ?: nowMs
            val sessionSamples = samples.filter {
                it.online && it.capturedAtMs in startAt..endAt
            }
            Session(
                startedAtMs = startAt,
                endedAtMs = record.cableDisconnectedAtUtc?.toEpochMilli()
                    ?: sessionSamples.lastOrNull()?.capturedAtMs?.coerceAtLeast(startAt)
                    ?: nowMs.coerceAtLeast(startAt),
                startSocPercent = sessionSamples.firstOrNull()?.socPercent,
                endSocPercent = sessionSamples.lastOrNull()?.socPercent,
                sampleCount = sessionSamples.size,
                status = if (record.cableDisconnectedAtUtc != null || record.status == "COMPLETED") {
                    Status.COMPLETED
                } else Status.CONNECTED,
                firstEnergyAtMs = record.firstEnergyAtUtc?.toEpochMilli(),
                lastEnergyAtMs = record.lastEnergyAtUtc?.toEpochMilli(),
                batteryTemperatureBeforeC = record.batteryTemperatureBeforeC,
                batteryTemperatureAfterC = record.batteryTemperatureAfterC
            )
        }

        // Preserve old sample-only history only outside intervals covered by durable sessions.
        val legacy = analyzeLegacy(samples).sessions.filter { candidate ->
            durable.none { stored ->
                val storedEnd = if (stored.status == Status.COMPLETED) stored.endedAtMs else nowMs
                candidate.startedAtMs <= storedEnd && candidate.endedAtMs >= stored.startedAtMs
            }
        }
        return Report(
            sessions = (legacy + durable).sortedByDescending { it.startedAtMs },
            sampleCount = samples.size
        )
    }

    private fun analyzeLegacy(samples: List<TripHistorySample>): Report {
        if (samples.isEmpty()) return Report.empty()
        val sessions = mutableListOf<Session>()
        var first: TripHistorySample? = null
        var last: TripHistorySample? = null
        var count = 0

        fun finish(status: Status, endAtMs: Long? = null, endSoc: Double? = null) {
            val start = first ?: return
            val end = last ?: start
            sessions += Session(
                startedAtMs = start.capturedAtMs,
                endedAtMs = endAtMs ?: end.capturedAtMs,
                startSocPercent = start.socPercent,
                endSocPercent = endSoc ?: end.socPercent,
                sampleCount = count,
                status = status
            )
            first = null
            last = null
            count = 0
        }

        for (sample in samples) {
            // Offline observations and long polling gaps cannot prove cable removal.
            if (!sample.online) continue
            if (sample.charging) {
                if (first == null) first = sample
                last = sample
                count++
            } else if (first != null) {
                finish(Status.COMPLETED, sample.capturedAtMs, sample.socPercent)
            }
        }
        if (first != null) finish(Status.CONNECTED)
        return Report(sessions.asReversed(), samples.size)
    }
}
