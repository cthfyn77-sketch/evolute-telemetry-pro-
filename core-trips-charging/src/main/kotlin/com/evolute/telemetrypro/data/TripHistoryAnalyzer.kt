package com.evolute.telemetrypro.data

import com.evolute.core.contracts.TripRecord
import com.evolute.core.contracts.ChargingSessionRecord

/** A normalized telemetry point used for trip metrics; persisted vehicle-state records own lifecycle boundaries. */
data class TripHistorySample(
    val capturedAtMs: Long,
    val odometerKm: Double,
    val socPercent: Double,
    val online: Boolean,
    val charging: Boolean = false,
    val stockRangeKm: Double? = null,
    val speedKmh: Double? = null,
    val ignitionOn: Boolean? = null,
    val parked: Boolean? = null,
)

object TripHistoryAnalyzer {
    /** Retained for analyses that require dense, continuous telemetry (not for trip boundaries). */
    const val MAX_SAMPLE_GAP_MS = 90_000L
    const val STATIONARY_END_MS = 15 * 60_000L
    const val CHARGE_RESUME_WINDOW_MS = 10 * 60_000L
    const val STATE_CONFIRMATION_GAP_MS = 90_000L
    const val CHARGE_START_AFTER_TRIP_MS = 15 * 60_000L

    data class Trip(
        val startedAtMs: Long,
        val endedAtMs: Long,
        val startOdometerKm: Double,
        val endOdometerKm: Double,
        val distanceKm: Double,
        val startSocPercent: Double?,
        val endSocPercent: Double?,
        /** Distance covered by intervals with trustworthy SOC deltas. */
        val efficiencyDistanceKm: Double = 0.0,
        /** SOC consumption summed only across intervals accepted by the shared SOC-event model. */
        val efficiencySocConsumedPercent: Double = 0.0,
        val efficiencyIntervalCount: Int = 0,
        val efficiencyExcludedIntervalCount: Int = 0,
        val efficiencyKmPerSocPercent: Double? = null,
        val chartPoints: List<TripChartPoint> = emptyList(),
        val completed: Boolean = true,
        val distanceAvailable: Boolean = true,
        /** Stable ID from the durable vehicle lifecycle record; null only for legacy reconstructed history. */
        val tripId: String? = null
    ) {
        val socUsedPercent: Double get() = efficiencySocConsumedPercent
        val energyConsumedKwh: Double?
            get() {
                val measuredDrop = efficiencySocConsumedPercent.takeIf { it.isFinite() && it > 0.0 }
                    ?: if (startSocPercent != null && endSocPercent != null) {
                        (startSocPercent - endSocPercent).coerceAtLeast(0.0)
                    } else null
                return measuredDrop?.let { 52.0 * it / 100.0 }
            }
        /** Trip average is derived from the canonical odometer distance and observed trip duration. */
        val averageSpeedKmh: Double?
            get() {
                if (!distanceAvailable || !distanceKm.isFinite() || distanceKm < 0.0) return null
                val duration = observedDurationMs
                if (duration <= 0L) return null
                val speed = distanceKm * 3_600_000.0 / duration.toDouble()
                return speed.takeIf { it.isFinite() && it in 0.0..250.0 }
            }
        val socPer100Km: Double?
            get() = efficiencyKmPerSocPercent?.takeIf { it > 0.0 }?.let { 100.0 / it }
        val kmPerSocPercent: Double? get() = efficiencyKmPerSocPercent
        /** Observed interval from the first odometer baseline to the last observed increase. */
        val observedDurationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0L)
    }

    data class DailySummary(
        val date: java.time.LocalDate,
        val tripCount: Int,
        val totalDistanceKm: Double,
        val totalObservedDurationMs: Long,
        val totalSocUsedPercent: Double,
        val averageSpeedKmh: Double?,
        val distanceMeasuredTripCount: Int = tripCount
    ) {
        val averageDistanceKm: Double
            get() = if (distanceMeasuredTripCount > 0) totalDistanceKm / distanceMeasuredTripCount else 0.0
    }

    /** Factual interval values for the combined per-trip consumption/speed chart. */
    data class TripChartPoint(
        val capturedAtMs: Long,
        val consumptionKwhPer100Km: Double?,
        val speedKmh: Double?,
        val breakBeforeConsumption: Boolean = false,
        val breakBeforeSpeed: Boolean = false,
        /** Cumulative distance from the beginning of this trip, in kilometres. */
        val distanceKm: Double? = null
    )

    data class Report(
        val trips: List<Trip>,
        val excludedGaps: Int,
        val ignoredOdometerJumps: Int,
        val sampleCount: Int,
        val distanceTodayKm: Double,
        val distanceSinceLastChargeKm: Double?,
        val dailySummaries: List<DailySummary> = emptyList(),
        val odometerIntervals: List<OdometerInterval> = emptyList()
    ) {
        val completedTrips: List<Trip> get() = trips.filter { it.completed }
        val totalDistanceKm: Double get() = trips.sumOf { it.distanceKm }
        val totalSocUsedPercent: Double get() = trips.sumOf { it.socUsedPercent }
        val averageDistanceKm: Double get() {
            val measured = trips.filter { it.distanceAvailable }
            return if (measured.isEmpty()) 0.0 else measured.sumOf { it.distanceKm } / measured.size
        }
        val longestTripKm: Double get() = trips.filter { it.distanceAvailable }.maxOfOrNull { it.distanceKm } ?: 0.0
        val totalObservedDurationMs: Long get() = trips.sumOf { it.observedDurationMs }
        val averageObservedDurationMs: Long get() =
            if (trips.isEmpty()) 0L else totalObservedDurationMs / trips.size
        val longestObservedDurationMs: Long get() = trips.maxOfOrNull { it.observedDurationMs } ?: 0L

        companion object {
            fun empty() = Report(emptyList(), 0, 0, 0, 0.0, null)
        }
    }

    data class OdometerInterval(
        val fromAtMs: Long,
        val toAtMs: Long,
        val distanceKm: Double
    )

    fun analyze(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: java.time.ZoneId = java.time.ZoneId.of("Europe/Moscow"),
        persistedTrips: List<TripRecord> = emptyList(),
        persistedChargingSessions: List<ChargingSessionRecord> = emptyList()
    ): Report {
        return analyzeByVehicleState(input, nowMs, zoneId, persistedTrips, persistedChargingSessions)
    }


    /** Latest fresh vehicle state: ignition ON and not parked means a trip is active. */
    fun currentDrivingState(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STATE_CONFIRMATION_GAP_MS
    ): Boolean? {
        val latest = input.maxByOrNull { it.capturedAtMs } ?: return null
        if (!latest.online || nowMs - latest.capturedAtMs !in 0..maxAgeMs) return null
        return drivingState(latest)
    }

    private fun drivingState(sample: TripHistorySample): Boolean? {
        if (!sample.online) return null
        if (sample.ignitionOn == false || sample.parked == true) return false
        if (sample.ignitionOn == true && sample.parked == false) return true
        return null
    }

    private fun analyzeByVehicleState(
        input: List<TripHistorySample>,
        nowMs: Long,
        zoneId: java.time.ZoneId,
        persistedTrips: List<TripRecord>,
        persistedChargingSessions: List<ChargingSessionRecord>
    ): Report {
        val samples = input.asSequence()
            .filter { it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        if (samples.isEmpty()) return mergePersistedLifecycleTrips(Report.empty(), emptyList(), persistedTrips, persistedChargingSessions, nowMs, zoneId)

        val trips = mutableListOf<Trip>()
        var start: TripHistorySample? = null
        var lastMovement: TripHistorySample? = null
        var distance = 0.0
        var previousOnline: TripHistorySample? = null
        var confirmedState: Boolean? = null
        var excludedGaps = 0
        var ignoredJumps = 0

        fun finish(endBoundary: TripHistorySample?, completed: Boolean) {
            val first = start
            val last = lastMovement
            if (first != null && last != null) {
                val end = endBoundary ?: last
                val tripSamples = samples.filter {
                    it.capturedAtMs in first.capturedAtMs..end.capturedAtMs
                }
                val efficiency = DrivingEfficiencyAnalyzer.analyze(tripSamples)
                val validSoc = tripSamples.mapNotNull { sample ->
                    sample.socPercent.takeIf { it.isFinite() && it in 0.0..100.0 }
                }
                trips += Trip(
                    startedAtMs = first.capturedAtMs,
                    endedAtMs = end.capturedAtMs,
                    startOdometerKm = first.odometerKm,
                    endOdometerKm = last.odometerKm,
                    distanceKm = distance,
                    startSocPercent = validSoc.firstOrNull(),
                    endSocPercent = validSoc.lastOrNull(),
                    efficiencyDistanceKm = efficiency.distanceKm,
                    efficiencySocConsumedPercent = efficiency.socConsumedPercent,
                    efficiencyIntervalCount = efficiency.intervalCount,
                    efficiencyExcludedIntervalCount = efficiency.excludedIntervalCount,
                    efficiencyKmPerSocPercent = efficiency.kmPerSocPercent,
                    chartPoints = buildChartPoints(tripSamples),
                    completed = completed
                )
            }
            start = null
            lastMovement = null
            distance = 0.0
        }

        fun addDistance(from: TripHistorySample, to: TripHistorySample) {
            val elapsed = to.capturedAtMs - from.capturedAtMs
            if (elapsed > MAX_SAMPLE_GAP_MS) excludedGaps++
            val delta = to.odometerKm - from.odometerKm
            if (delta > 0.0 && isPlausibleDistance(delta, elapsed)) {
                distance += delta
                lastMovement = to
            } else if (delta != 0.0) {
                ignoredJumps++
            }
        }

        fun mergeAfterCharge(firstActive: TripHistorySample): Boolean {
            val previousTrip = trips.lastOrNull() ?: return false
            val between = samples.filter {
                it.capturedAtMs >= previousTrip.endedAtMs &&
                    it.capturedAtMs <= firstActive.capturedAtMs
            }
            val firstCharge = between.firstOrNull { it.charging } ?: return false
            val lastCharge = between.lastOrNull { it.charging } ?: return false
            val afterCharge = between.firstOrNull {
                it.capturedAtMs > lastCharge.capturedAtMs && it.online && !it.charging
            } ?: return false
            if (firstCharge.capturedAtMs - previousTrip.endedAtMs !in 0..CHARGE_START_AFTER_TRIP_MS) return false
            if (firstActive.capturedAtMs - afterCharge.capturedAtMs !in 0..CHARGE_RESUME_WINDOW_MS) return false
            val resumedMovement = samples.zipWithNext().any { (from, to) ->
                from.capturedAtMs >= firstActive.capturedAtMs &&
                    to.capturedAtMs <= afterCharge.capturedAtMs + CHARGE_RESUME_WINDOW_MS &&
                    from.online && to.online && !from.charging && !to.charging &&
                    to.odometerKm > from.odometerKm &&
                    isPlausibleDistance(to.odometerKm - from.odometerKm, to.capturedAtMs - from.capturedAtMs)
            }
            if (!resumedMovement) return false

            trips.removeAt(trips.lastIndex)
            start = samples.firstOrNull { it.capturedAtMs == previousTrip.startedAtMs } ?: firstActive
            distance = previousTrip.distanceKm
            lastMovement = samples.lastOrNull {
                it.capturedAtMs <= previousTrip.endedAtMs && it.online && !it.charging
            } ?: firstActive
            return true
        }

        for (sample in samples) {
            if (!sample.online) continue
            val state = drivingState(sample)
            val previous = previousOnline
            if (confirmedState == true && previous != null &&
                drivingState(previous) == true && !previous.charging &&
                sample.capturedAtMs > previous.capturedAtMs
            ) addDistance(previous, sample)
            if (state != null && state != confirmedState) {
                if (state) {
                    val mergedAfterCharge = mergeAfterCharge(sample)
                    if (!mergedAfterCharge) {
                        start = sample
                        lastMovement = sample
                        distance = 0.0
                    } else if (previous?.charging == true) {
                        // Include the plausible odometer delta from the last charging
                        // snapshot to the first active snapshot when the legs are merged.
                        addDistance(previous, sample)
                    }
                    confirmedState = true
                } else {
                    finish(sample, completed = true)
                    confirmedState = false
                }
            }
            previousOnline = sample
        }

        if (start != null) {
            finish(samples.lastOrNull { it.online }, completed = false)
        }

        val orderedTrips = mergePersistedLifecycleTrips(Report(trips.asReversed(), excludedGaps, ignoredJumps, samples.size, 0.0, null), samples, persistedTrips, persistedChargingSessions, nowMs, zoneId).trips
        val dayStart = java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zoneId)
            .atStartOfDay(zoneId).toInstant().toEpochMilli()
        val odometerIntervals = acceptedOdometerIntervals(samples)
        val distanceToday = odometerIntervals.sumOf { interval ->
            if (interval.fromAtMs >= dayStart && interval.toAtMs >= dayStart &&
                interval.toAtMs <= nowMs
            ) interval.distanceKm else 0.0
        }
        val lastChargeAtMs = samples.lastOrNull { it.charging }?.capturedAtMs
        val sinceLastCharge = lastChargeAtMs?.let { chargeAt ->
            odometerIntervals.filter { it.fromAtMs >= chargeAt }.sumOf { it.distanceKm }
        }
        val dailySummaries = orderedTrips
            .filter { it.completed }
            .groupBy {
                java.time.Instant.ofEpochMilli(it.startedAtMs).atZone(zoneId).toLocalDate()
            }
            .entries
            .sortedByDescending { it.key }
            .map { (date, dayTrips) ->
                DailySummary(
                    date = date,
                    tripCount = dayTrips.size,
                    totalDistanceKm = dayTrips.filter { it.distanceAvailable }.sumOf { it.distanceKm },
                    totalObservedDurationMs = dayTrips.sumOf { it.observedDurationMs },
                    totalSocUsedPercent = dayTrips.sumOf { it.socUsedPercent },
                    averageSpeedKmh = dayTrips.mapNotNull { it.averageSpeedKmh }.takeIf { it.isNotEmpty() }?.average(),
                    distanceMeasuredTripCount = dayTrips.count { it.distanceAvailable }
                )
            }
        return Report(
            orderedTrips, excludedGaps, ignoredJumps, samples.size,
            distanceToday, sinceLastCharge, dailySummaries, odometerIntervals
        )
    }


    /**
     * Persisted vehicle-state records are the authority for lifecycle boundaries.
     * Snapshot-derived trips are retained only for historical periods that have no
     * persisted lifecycle record, preventing two independent state machines from
     * creating duplicate or cross-merged trips.
     */
    private fun mergePersistedLifecycleTrips(
        base: Report,
        samples: List<TripHistorySample>,
        persisted: List<TripRecord>,
        chargingSessions: List<ChargingSessionRecord>,
        nowMs: Long,
        zoneId: java.time.ZoneId
    ): Report {
        if (persisted.isEmpty()) return base

        val lifecycleTrips = persisted.sortedBy { it.startedAtUtc }.map { record ->
            val startedAtMs = record.startedAtUtc.toEpochMilli()
            val endedAtMs = record.endedAtUtc?.toEpochMilli() ?: nowMs
            val tripSamples = samples.asSequence()
                .filter { it.online && it.capturedAtMs in startedAtMs..endedAtMs }
                .filter { it.odometerKm.isFinite() && it.odometerKm >= 0.0 }
                .sortedBy { it.capturedAtMs }
                .distinctBy { it.capturedAtMs }
                .toList()
            val efficiency = DrivingEfficiencyAnalyzer.analyze(tripSamples)
            val validSoc = tripSamples.mapNotNull { sample ->
                sample.socPercent.takeIf { it.isFinite() && it in 0.0..100.0 }
            }
            val startOdometer = record.startOdometerKm ?: tripSamples.firstOrNull()?.odometerKm
            val endOdometer = record.endOdometerKm ?: tripSamples.lastOrNull()?.odometerKm
            val distanceAvailable = startOdometer != null && endOdometer != null &&
                startOdometer.isFinite() && endOdometer.isFinite() && endOdometer >= startOdometer
            val startSoc = record.startSocPercent ?: validSoc.firstOrNull()
            val endSoc = record.endSocPercent ?: validSoc.lastOrNull()
            val measuredSocDrop = if (efficiency.socConsumedPercent > 0.0) {
                efficiency.socConsumedPercent
            } else if (startSoc != null && endSoc != null) {
                (startSoc - endSoc).coerceAtLeast(0.0)
            } else 0.0
            Trip(
                startedAtMs = startedAtMs,
                endedAtMs = record.endedAtUtc?.toEpochMilli()
                    ?: tripSamples.lastOrNull()?.capturedAtMs?.coerceAtLeast(startedAtMs)
                    ?: startedAtMs,
                startOdometerKm = startOdometer ?: 0.0,
                endOdometerKm = endOdometer ?: startOdometer ?: 0.0,
                distanceKm = if (distanceAvailable) endOdometer!! - startOdometer!! else 0.0,
                startSocPercent = startSoc,
                endSocPercent = endSoc,
                efficiencyDistanceKm = efficiency.distanceKm,
                efficiencySocConsumedPercent = measuredSocDrop,
                efficiencyIntervalCount = efficiency.intervalCount,
                efficiencyExcludedIntervalCount = efficiency.excludedIntervalCount,
                efficiencyKmPerSocPercent = efficiency.kmPerSocPercent,
                chartPoints = buildChartPoints(tripSamples),
                completed = record.endedAtUtc != null,
                distanceAvailable = distanceAvailable,
                tripId = record.tripId
            )
        }

        val mergedLifecycleTrips = mergeTripsAcrossCharging(lifecycleTrips, chargingSessions, samples)

        // Preserve pre-migration history only where it does not overlap a durable lifecycle.
        val legacyTrips = base.trips.filter { candidate ->
            mergedLifecycleTrips.none { durable ->
                val durableEnd = if (durable.completed) durable.endedAtMs else nowMs
                candidate.startedAtMs <= durableEnd + STATE_CONFIRMATION_GAP_MS &&
                    candidate.endedAtMs >= durable.startedAtMs - STATE_CONFIRMATION_GAP_MS
            }
        }
        val ordered = (legacyTrips + mergedLifecycleTrips).sortedByDescending { it.startedAtMs }
        val daily = ordered.filter { it.completed }
            .groupBy { java.time.Instant.ofEpochMilli(it.startedAtMs).atZone(zoneId).toLocalDate() }
            .entries.sortedByDescending { it.key }
            .map { (date, dayTrips) ->
                DailySummary(
                    date = date,
                    tripCount = dayTrips.size,
                    totalDistanceKm = dayTrips.filter { it.distanceAvailable }.sumOf { it.distanceKm },
                    totalObservedDurationMs = dayTrips.sumOf { it.observedDurationMs },
                    totalSocUsedPercent = dayTrips.sumOf { it.socUsedPercent },
                    averageSpeedKmh = dayTrips.mapNotNull { it.averageSpeedKmh }
                        .takeIf { it.isNotEmpty() }?.average(),
                    distanceMeasuredTripCount = dayTrips.count { it.distanceAvailable }
                )
            }
        return base.copy(trips = ordered, dailySummaries = daily)
    }


    /**
     * The user-defined charge pause rule joins two durable trip legs only when
     * the cable was connected within 15 minutes of the first stop and the next
     * ignition/parking trip began within 10 minutes after unplugging.
     */
    private fun mergeTripsAcrossCharging(
        trips: List<Trip>,
        sessions: List<ChargingSessionRecord>,
        samples: List<TripHistorySample>
    ): List<Trip> {
        if (trips.size < 2 || sessions.isEmpty()) return trips
        val orderedTrips = trips.sortedBy { it.startedAtMs }
        val completedSessions = sessions.filter { it.cableDisconnectedAtUtc != null }
            .sortedBy { it.cableConnectedAtUtc }
        val merged = mutableListOf<Trip>()
        for (next in orderedTrips) {
            val previous = merged.lastOrNull()
            if (previous == null || !previous.completed) {
                merged += next
                continue
            }
            val sessionsBetweenTrips = completedSessions.filter { session ->
                val connectedAt = session.cableConnectedAtUtc.toEpochMilli()
                val disconnectedAt = session.cableDisconnectedAtUtc!!.toEpochMilli()
                connectedAt >= previous.endedAtMs && disconnectedAt <= next.startedAtMs
            }
            val firstCharge = sessionsBetweenTrips.firstOrNull()
            val lastCharge = sessionsBetweenTrips.lastOrNull()
            val disconnectedAtMs = lastCharge?.cableDisconnectedAtUtc?.toEpochMilli()
            val chargePauseQualifies = firstCharge != null && lastCharge != null &&
                firstCharge.cableConnectedAtUtc.toEpochMilli() - previous.endedAtMs in
                    0..CHARGE_START_AFTER_TRIP_MS.toLong() &&
                disconnectedAtMs != null &&
                next.startedAtMs >= disconnectedAtMs &&
                hasConfirmedMovementAfterCharge(samples, next.startedAtMs, disconnectedAtMs)
            if (!chargePauseQualifies) {
                merged += next
                continue
            }

            val first = merged.removeAt(merged.lastIndex)
            val distanceAvailable = first.distanceAvailable && next.distanceAvailable &&
                next.endOdometerKm >= first.startOdometerKm
            val socUsed = consumedSoc(first) + consumedSoc(next)
            val efficiencyDistance = first.efficiencyDistanceKm + next.efficiencyDistanceKm
            merged += first.copy(
                endedAtMs = next.endedAtMs,
                endOdometerKm = next.endOdometerKm,
                distanceKm = if (distanceAvailable) next.endOdometerKm - first.startOdometerKm else 0.0,
                endSocPercent = next.endSocPercent,
                efficiencyDistanceKm = efficiencyDistance,
                efficiencySocConsumedPercent = socUsed,
                efficiencyIntervalCount = first.efficiencyIntervalCount + next.efficiencyIntervalCount,
                efficiencyExcludedIntervalCount = first.efficiencyExcludedIntervalCount + next.efficiencyExcludedIntervalCount,
                efficiencyKmPerSocPercent = if (socUsed > 0.0 && efficiencyDistance > 0.0) efficiencyDistance / socUsed else null,
                chartPoints = first.chartPoints + next.chartPoints,
                completed = next.completed,
                distanceAvailable = distanceAvailable
            )
        }
        return merged.sortedByDescending { it.startedAtMs }
    }

    /**
     * A short ignition/parking transition alone is not enough to merge a charge pause.
     * Require a positive, plausible odometer delta after the resumed trip's state start,
     * and require that movement evidence arrives within ten minutes of unplugging.
     */
    private fun hasConfirmedMovementAfterCharge(
        samples: List<TripHistorySample>,
        tripStartedAtMs: Long,
        cableDisconnectedAtMs: Long
    ): Boolean {
        val eligible = samples.asSequence()
            .filter {
                it.capturedAtMs >= maxOf(tripStartedAtMs, cableDisconnectedAtMs) &&
                    it.online && !it.charging && it.ignitionOn == true && it.parked == false &&
                    it.odometerKm.isFinite() && it.odometerKm >= 0.0
            }
            .sortedBy { it.capturedAtMs }
            .toList()
        return eligible.zipWithNext().any { (from, to) ->
            val delta = to.odometerKm - from.odometerKm
            delta > 0.0 &&
                isPlausibleDistance(delta, to.capturedAtMs - from.capturedAtMs) &&
                to.capturedAtMs - cableDisconnectedAtMs in 0..CHARGE_RESUME_WINDOW_MS.toLong()
        }
    }

    private fun consumedSoc(trip: Trip): Double =
        trip.efficiencySocConsumedPercent.takeIf { it.isFinite() && it > 0.0 }
            ?: if (trip.startSocPercent != null && trip.endSocPercent != null) {
                (trip.startSocPercent - trip.endSocPercent).coerceAtLeast(0.0)
            } else 0.0


    private fun buildChartPoints(samples: List<TripHistorySample>): List<TripChartPoint> {
        val result = mutableListOf<TripChartPoint>()
        var previous: TripHistorySample? = null
        var nextCheckpointOdometer: Double? = null
        var previousCheckpointAtMs: Double? = null
        var distanceCoveredKm = 0.0
        var gapPending = false

        fun resetAt(sample: TripHistorySample) {
            if (result.isEmpty()) {
                result += TripChartPoint(
                    capturedAtMs = sample.capturedAtMs,
                    consumptionKwhPer100Km = null,
                    speedKmh = 0.0,
                    distanceKm = 0.0
                )
            }
            previous = sample
            nextCheckpointOdometer = sample.odometerKm + 1.0
            previousCheckpointAtMs = sample.capturedAtMs.toDouble()
        }

        for (sample in samples) {
            if (sample.charging) {
                if (previous != null) gapPending = true
                previous = null
                nextCheckpointOdometer = null
                previousCheckpointAtMs = null
                continue
            }

            // Keep the last online baseline through offline snapshots. On reconnect,
            // calculate one aggregate distance/time delta instead of dropping the interval.
            if (!sample.online) {
                if (previous != null) gapPending = true
                continue
            }

            val from = previous
            if (from == null) {
                resetAt(sample)
                continue
            }

            val elapsedMs = sample.capturedAtMs - from.capturedAtMs
            val deltaKm = sample.odometerKm - from.odometerKm
            val validInterval = elapsedMs > 0L && deltaKm >= 0.0 &&
                (deltaKm == 0.0 || isPlausibleDistance(deltaKm, elapsedMs))

            if (!validInterval) {
                gapPending = true
                resetAt(sample)
                continue
            }

            // A long interval is still usable: each kilometre checkpoint uses the
            // average speed derived from the last and the new trusted odometer/time values.
            if (elapsedMs > MAX_SAMPLE_GAP_MS) gapPending = true

            if (deltaKm > 0.0) {
                var checkpoint = nextCheckpointOdometer
                var previousCheckpointAt = previousCheckpointAtMs
                while (checkpoint != null && checkpoint <= sample.odometerKm + 1e-9) {
                    val fraction = ((checkpoint - from.odometerKm) / deltaKm).coerceIn(0.0, 1.0)
                    val checkpointAtMs = from.capturedAtMs + fraction * elapsedMs
                    val intervalMs = previousCheckpointAt?.let { checkpointAtMs - it }
                    if (intervalMs != null && intervalMs > 0.0) {
                        val speedKmh = 3_600_000.0 / intervalMs
                        if (speedKmh.isFinite() && speedKmh in 0.0..250.0) {
                            result += TripChartPoint(
                                capturedAtMs = checkpointAtMs.toLong(),
                                consumptionKwhPer100Km = null,
                                speedKmh = speedKmh,
                                breakBeforeSpeed = gapPending,
                                distanceKm = distanceCoveredKm + (checkpoint - from.odometerKm)
                            )
                            gapPending = false
                        } else {
                            gapPending = true
                        }
                    }
                    previousCheckpointAt = checkpointAtMs
                    checkpoint += 1.0
                }
                nextCheckpointOdometer = checkpoint
                previousCheckpointAtMs = previousCheckpointAt
                distanceCoveredKm += deltaKm
            }
            previous = sample
        }
        return result
    }

    private fun acceptedOdometerIntervals(samples: List<TripHistorySample>): List<OdometerInterval> {
        val result = ArrayList<OdometerInterval>()
        var baseline: TripHistorySample? = null
        var chargingSinceBaseline = false

        for (sample in samples) {
            if (sample.charging) {
                if (sample.online) {
                    val previous = baseline
                    if (previous != null && !chargingSinceBaseline) {
                        val elapsed = sample.capturedAtMs - previous.capturedAtMs
                        val delta = sample.odometerKm - previous.odometerKm
                        if (delta > 0.0 && isPlausibleDistance(delta, elapsed)) {
                            result += OdometerInterval(previous.capturedAtMs, sample.capturedAtMs, delta)
                        }
                    }
                    baseline = sample
                }
                chargingSinceBaseline = true
                continue
            }
            if (!sample.online) continue

            val previous = baseline
            if (previous != null && (!chargingSinceBaseline || previous.charging)) {
                val elapsed = sample.capturedAtMs - previous.capturedAtMs
                val delta = sample.odometerKm - previous.odometerKm
                if (delta > 0.0 && isPlausibleDistance(delta, elapsed)) {
                    result += OdometerInterval(previous.capturedAtMs, sample.capturedAtMs, delta)
                }
            }
            baseline = sample
            chargingSinceBaseline = false
        }
        return result
    }

    private fun isPlausibleDistance(deltaKm: Double, elapsedMs: Long): Boolean =
        OdometerDistanceValidator.isPlausible(deltaKm, elapsedMs)
}
