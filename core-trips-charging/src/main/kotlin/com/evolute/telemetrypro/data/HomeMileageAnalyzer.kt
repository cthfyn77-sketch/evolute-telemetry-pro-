package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Home-screen mileage derived only from persisted, online vehicle odometer samples.
 *
 * Daily mileage starts at the first online odometer reading of the current Moscow day.
 * Distance since charge starts at the odometer reading on the first confirmed online
 * sample after cable removal, within the 30-minute boundary trust window.
 */
object HomeMileageAnalyzer {
    const val MAX_ODOMETER_AGE_MS = 30 * 60_000L
    // Home tiles may span slower EVACONNECT updates than trip reconstruction.
    // Keep a finite continuity window, then validate the implied average speed.
    const val MAX_SAMPLE_GAP_MS = 30 * 60_000L

    data class Result(
        val dailyMileageKm: Double?,
        val distanceSinceLastChargeKm: Double?
    )

    private data class ChargeRun(
        val firstChargingSample: TripHistorySample,
        val lastChargingSample: TripHistorySample,
        val unplugSample: TripHistorySample?
    ) {
        val isTrustworthy: Boolean
            get() = unplugSample?.let {
                it.capturedAtMs - lastChargingSample.capturedAtMs in 0..MAX_ODOMETER_AGE_MS
            } == true
    }

    /**
     * Prefer the canonical trip ledger for the daily tile when it has measured trips.
     * Lifecycle records retain the start/end odometer even when telemetry polling has
     * a long gap, so a real completed trip is not lost by the snapshot continuity window.
     * Trips crossing midnight remain attributed to their start date.
     */
    fun dailyMileageFromTrips(
        trips: List<TripHistoryAnalyzer.Trip>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): Double? {
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val todayTrips = trips.filter { trip ->
            LocalDate.ofInstant(Instant.ofEpochMilli(trip.startedAtMs), zoneId) == today &&
                trip.distanceAvailable && trip.distanceKm.isFinite() && trip.distanceKm >= 0.0
        }
        return todayTrips.takeIf { it.isNotEmpty() }?.sumOf { it.distanceKm }
    }

    fun analyze(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): Result {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L &&
                    it.capturedAtMs <= nowMs &&
                    it.odometerKm.isFinite() &&
                    it.odometerKm >= 0.0
            }
            // Keep same-timestamp rows: charging/cable state transitions can occur
            // in separate persisted snapshots. Kotlin's sort is stable; DB order is id-stable.
            .sortedBy { it.capturedAtMs }
            .toList()

        if (samples.isEmpty()) return Result(null, null)

        val dayStartMs = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
            .atStartOfDay(zoneId).toInstant().toEpochMilli()

        // The first online odometer reading recorded on this Moscow calendar day
        // is the day's anchor. Never carry yesterday's odometer into today's tile.
        val todaySamples = samples.filter {
            it.online && it.capturedAtMs >= dayStartMs
        }
        val dayBaseline = todaySamples.firstOrNull()
        val dailyEnd = todaySamples.lastOrNull()
        val dailyMileage = when {
            dayBaseline == null -> 0.0
            dailyEnd == null -> 0.0
            else -> acceptedDistanceBetween(samples, dayBaseline, dailyEnd)
        }

        val chargeRuns = findChargeRuns(samples)
        val sinceLastCharge = distanceSinceLastTrustworthyCharge(samples, chargeRuns)

        return Result(dailyMileage, sinceLastCharge)
    }

    private fun findChargeRuns(samples: List<TripHistorySample>): List<ChargeRun> {
        val runs = mutableListOf<ChargeRun>()
        var firstCharging: TripHistorySample? = null
        var lastCharging: TripHistorySample? = null

        for (sample in samples) {
            if (sample.charging) {
                if (sample.online) {
                    if (firstCharging == null) firstCharging = sample
                    lastCharging = sample
                }
            } else if (sample.online && firstCharging != null && lastCharging != null) {
                runs += ChargeRun(firstCharging, lastCharging, sample)
                firstCharging = null
                lastCharging = null
            }
        }

        if (firstCharging != null && lastCharging != null) {
            // An active or not-yet-observed cable removal must not reset the tile.
            runs += ChargeRun(firstCharging, lastCharging, null)
        }
        return runs
    }

    private fun distanceSinceLastTrustworthyCharge(
        samples: List<TripHistorySample>,
        chargeRuns: List<ChargeRun>
    ): Double? {
        if (chargeRuns.isEmpty()) return null

        val lastTrustworthyIndex = chargeRuns.indexOfLast { it.isTrustworthy }
        if (lastTrustworthyIndex < 0) return null

        val trustedRun = chargeRuns[lastTrustworthyIndex]
        val endSample = if (lastTrustworthyIndex == chargeRuns.lastIndex) {
            samples.lastOrNull { it.online }
        } else {
            // A newer charge has no trustworthy unplug boundary. Freeze the last
            // known value immediately before that uncertain charge instead of
            // resetting to a guessed odometer.
            val firstUncertainRun = chargeRuns[lastTrustworthyIndex + 1]
            samples.lastOrNull {
                it.online &&
                    !it.charging &&
                    it.capturedAtMs < firstUncertainRun.firstChargingSample.capturedAtMs
            }
        } ?: return null

        // Start at the first online sample after cable removal. The odometer may
        // change while the connector is being removed, so that boundary delta is excluded.
        val postUnplugSample = trustedRun.unplugSample ?: return null
        if (endSample.capturedAtMs < postUnplugSample.capturedAtMs) return null
        return acceptedDistanceBetween(samples, postUnplugSample, endSample)
    }

    /**
     * Sum only positive, plausible odometer intervals. The last road interval before
     * cable insertion and the first interval after removal are retained; odometer
     * changes during a connected charging session are excluded.
     */
    private fun acceptedDistanceBetween(
        samples: List<TripHistorySample>,
        start: TripHistorySample,
        end: TripHistorySample
    ): Double {
        // Use the persisted sample order (captured_ms, then SQLite id), not timestamps
        // alone. A cable-removal transition can be a second row with the same timestamp
        // as the day's first sample; it must still clear the charging state.
        val startIndex = samples.indexOfFirst { it === start }
        if (startIndex < 0) return 0.0
        val endIndex = if (start === end) startIndex else
            (startIndex + 1 until samples.size).firstOrNull { samples[it] === end } ?: return 0.0
        if (endIndex <= startIndex) return 0.0

        var baseline = start
        var chargingSinceBaseline = start.charging
        var totalKm = 0.0

        for (sampleIndex in (startIndex + 1)..endIndex) {
            val sample = samples[sampleIndex]

            if (sample.charging) {
                if (sample.online) {
                    val previous = baseline
                    if (previous.online && !chargingSinceBaseline && !previous.charging) {
                        totalKm += acceptedDelta(previous, sample)
                    }
                    baseline = sample
                }
                chargingSinceBaseline = true
                continue
            }

            if (!sample.online) {
                // An explicit offline snapshot breaks continuity: never bridge its distance.
                baseline = sample
                chargingSinceBaseline = sample.charging
                continue
            }

            val previous = baseline
            if (previous.online && !chargingSinceBaseline && !previous.charging) {
                totalKm += acceptedDelta(previous, sample)
            }
            baseline = sample
            chargingSinceBaseline = false
        }

        return totalKm.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    }

    private fun acceptedDelta(from: TripHistorySample, to: TripHistorySample): Double {
        val elapsedMs = to.capturedAtMs - from.capturedAtMs
        val deltaKm = to.odometerKm - from.odometerKm
        return if (
            deltaKm > 0.0 &&
            elapsedMs > 0L &&
            elapsedMs <= MAX_SAMPLE_GAP_MS &&
            OdometerDistanceValidator.isPlausible(deltaKm, elapsedMs)
        ) deltaKm else 0.0
    }
}
