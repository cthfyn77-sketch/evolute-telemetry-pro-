package com.evolute.telemetrypro.data

/** A locally captured telemetry point used for conservative odometer-only trip reconstruction. */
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
    val ready: Boolean? = null
)

object TripHistoryAnalyzer {
    const val MIN_TRIP_START_DISTANCE_KM = 0.5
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
        val completed: Boolean = true
    ) {
        val socUsedPercent: Double get() = efficiencySocConsumedPercent
        /** Average speed is omitted until a trustworthy vehicle speed source is confirmed. */
        val averageSpeedKmh: Double? get() = null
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
        val averageSpeedKmh: Double?
    ) {
        val averageDistanceKm: Double
            get() = if (tripCount > 0) totalDistanceKm / tripCount else 0.0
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
        val averageDistanceKm: Double get() =
            if (trips.isEmpty()) 0.0 else totalDistanceKm / trips.size
        val longestTripKm: Double get() = trips.maxOfOrNull { it.distanceKm } ?: 0.0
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
        zoneId: java.time.ZoneId = java.time.ZoneId.of("Europe/Moscow")
    ): Report {
        val hasVehicleState = input.any { it.ignitionOn != null || it.parked != null || it.ready != null }
        return if (hasVehicleState) analyzeByVehicleState(input, nowMs, zoneId)
        else analyzeLegacy(input, nowMs, zoneId)
    }


    /**
     * Returns the latest confirmed driving state only when the two newest
     * consecutive snapshots are online, agree, and are still fresh.
     * true = ignition on and not parked; false = parked or ignition off.
     */
    fun currentDrivingState(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STATE_CONFIRMATION_GAP_MS
    ): Boolean? {
        val latest = input.sortedBy { it.capturedAtMs }.distinctBy { it.capturedAtMs }.takeLast(2)
        if (latest.size != 2) return null
        val first = latest[0]
        val last = latest[1]
        if (!first.online || !last.online) return null
        val firstState = drivingState(first) ?: return null
        val lastState = drivingState(last) ?: return null
        if (firstState != lastState) return null
        if (last.capturedAtMs - first.capturedAtMs !in 1..STATE_CONFIRMATION_GAP_MS) return null
        if (nowMs - last.capturedAtMs !in 0..maxAgeMs) return null
        return lastState
    }

    private fun drivingState(sample: TripHistorySample): Boolean? {
        if (!sample.online) return null
        if (sample.ready == false || sample.ignitionOn == false || sample.parked == true) return false
        if (sample.ready == true && !sample.charging) return true
        if (sample.ready == null && sample.ignitionOn == true && sample.parked == false && !sample.charging) return true
        return null
    }

    private fun analyzeByVehicleState(
        input: List<TripHistorySample>,
        nowMs: Long,
        zoneId: java.time.ZoneId
    ): Report {
        val samples = input.asSequence()
            .filter { it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        if (samples.size < 2) return Report(emptyList(), 0, 0, samples.size, 0.0, null)

        val trips = mutableListOf<Trip>()
        var start: TripHistorySample? = null
        var lastMovement: TripHistorySample? = null
        var distance = 0.0
        var pendingStart: TripHistorySample? = null
        var pendingDistance = 0.0
        var previousOnline: TripHistorySample? = null
        var confirmedState: Boolean? = null
        var candidateState: Boolean? = null
        var candidateFirst: TripHistorySample? = null
        var candidateCount = 0
        var excludedGaps = 0
        var ignoredJumps = 0

        fun finish(endBoundary: TripHistorySample?, completed: Boolean) {
            val first = start
            val last = lastMovement
            if (first != null && last != null && distance > 0.0) {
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
            pendingStart = null
            pendingDistance = 0.0
        }

        fun addDistance(from: TripHistorySample, to: TripHistorySample) {
            val elapsed = to.capturedAtMs - from.capturedAtMs
            val delta = to.odometerKm - from.odometerKm
            if (delta > 0.0 && isPlausibleDistance(delta, elapsed)) {
                if (start == null) {
                    if (pendingStart == null) pendingStart = from
                    pendingDistance += delta
                    if (pendingDistance >= MIN_TRIP_START_DISTANCE_KM) {
                        start = pendingStart
                        distance = pendingDistance
                        lastMovement = to
                        pendingStart = null
                        pendingDistance = 0.0
                    }
                } else {
                    distance += delta
                    lastMovement = to
                }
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
            pendingStart = null
            pendingDistance = 0.0
            lastMovement = samples.lastOrNull {
                it.capturedAtMs <= previousTrip.endedAtMs && it.online && !it.charging
            } ?: firstActive
            return true
        }

        for (sample in samples) {
            if (!sample.online) {
                candidateState = null
                candidateFirst = null
                candidateCount = 0
                continue
            }

            val state = drivingState(sample)
            val previous = previousOnline
            val isSecondInactive = state == false && candidateState == false && candidateCount >= 1
            if (confirmedState == true && previous != null && !isSecondInactive &&
                !previous.charging && sample.capturedAtMs > previous.capturedAtMs
            ) {
                if (sample.capturedAtMs - previous.capturedAtMs > MAX_SAMPLE_GAP_MS) excludedGaps++
                // The first cable-insertion snapshot can still contain the final road delta.
                // No distance is counted between two charging snapshots or after unplugging.
                if (!previous.charging) addDistance(previous, sample)
            }

            if (state == null) {
                candidateState = null
                candidateFirst = null
                candidateCount = 0
            } else {
                val candidateElapsed = candidateFirst?.let { sample.capturedAtMs - it.capturedAtMs }
                if (candidateState == state && candidateElapsed != null &&
                    candidateElapsed in 1..STATE_CONFIRMATION_GAP_MS
                ) {
                    candidateCount++
                } else {
                    candidateState = state
                    candidateFirst = sample
                    candidateCount = 1
                }

                if (candidateCount >= 2 && confirmedState != state) {
                    val firstConfirmedSample = candidateFirst ?: sample
                    if (state) {
                        if (!mergeAfterCharge(firstConfirmedSample)) {
                            start = firstConfirmedSample
                            lastMovement = null
                            distance = 0.0
                            pendingStart = null
                            pendingDistance = 0.0
                        }
                        // Count the first confirmed active interval from its own baseline.
                        if (!firstConfirmedSample.charging && !sample.charging) {
                            addDistance(firstConfirmedSample, sample)
                        }
                    } else {
                        finish(firstConfirmedSample, completed = true)
                    }
                    confirmedState = state
                }
            }

            previousOnline = sample
        }

        if (start != null) {
            finish(samples.lastOrNull { it.online }, completed = false)
        }

        val orderedTrips = trips.asReversed()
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
                    totalDistanceKm = dayTrips.sumOf { it.distanceKm },
                    totalObservedDurationMs = dayTrips.sumOf { it.observedDurationMs },
                    totalSocUsedPercent = dayTrips.sumOf { it.socUsedPercent },
                    averageSpeedKmh = dayTrips.mapNotNull { it.averageSpeedKmh }
                        .takeIf { it.isNotEmpty() }?.average()
                )
            }
        return Report(
            orderedTrips, excludedGaps, ignoredJumps, samples.size,
            distanceToday, sinceLastCharge, dailySummaries, odometerIntervals
        )
    }

    private fun analyzeLegacy(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: java.time.ZoneId = java.time.ZoneId.of("Europe/Moscow")
    ): Report {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0
            }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        if (samples.size < 2) return Report(emptyList(), 0, 0, samples.size, 0.0, null)

        val trips = mutableListOf<Trip>()
        var start: TripHistorySample? = null
        var lastMovement: TripHistorySample? = null
        var distance = 0.0
        var pendingStart: TripHistorySample? = null
        var pendingDistance = 0.0
        var previousOnline: TripHistorySample? = null
        var chargingActive = false
        var lastChargingAtMs: Long? = null
        var chargeEndedAtMs: Long? = null
        var excludedGaps = 0
        var ignoredJumps = 0

        fun finish(completed: Boolean = true) {
            val first = start
            val last = lastMovement
            if (first != null && last != null && distance > 0.0) {
                val tripSamples = samples.filter {
                    it.capturedAtMs in first.capturedAtMs..last.capturedAtMs
                }
                val efficiency = DrivingEfficiencyAnalyzer.analyze(tripSamples)
                val validSoc = tripSamples.mapNotNull { sample ->
                    sample.socPercent.takeIf { it.isFinite() && it in 0.0..100.0 }
                }
                trips += Trip(
                    startedAtMs = first.capturedAtMs,
                    endedAtMs = last.capturedAtMs,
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
            pendingStart = null
            pendingDistance = 0.0
        }

        fun addMovement(from: TripHistorySample, to: TripHistorySample, deltaKm: Double) {
            if (start == null) {
                if (pendingStart == null) pendingStart = from
                pendingDistance += deltaKm
                if (pendingDistance >= MIN_TRIP_START_DISTANCE_KM) {
                    start = pendingStart
                    distance = pendingDistance
                    lastMovement = to
                    pendingStart = null
                    pendingDistance = 0.0
                }
            } else {
                distance += deltaKm
                lastMovement = to
            }
        }

        for (sample in samples) {
            if (sample.charging) {
                if (sample.online) {
                    val previous = previousOnline
                    if (previous != null && !chargingActive && !previous.charging) {
                        val elapsed = sample.capturedAtMs - previous.capturedAtMs
                        val delta = sample.odometerKm - previous.odometerKm
                        if (delta > 0.0) {
                            if (isPlausibleDistance(delta, elapsed)) {
                                // This increment was observed before/at cable insertion.
                                addMovement(previous, sample, delta)
                            } else {
                                ignoredJumps++
                            }
                        } else if (delta == 0.0) {
                            val last = lastMovement
                            if (last != null &&
                                sample.capturedAtMs - last.capturedAtMs >= STATIONARY_END_MS
                            ) finish()
                        }
                    }
                    previousOnline = sample
                }
                chargingActive = true
                lastChargingAtMs = sample.capturedAtMs
                chargeEndedAtMs = null
                continue
            }

            // Offline snapshots are continuity markers only. They never close a trip.
            if (!sample.online) continue

            val previous = previousOnline
            if (chargingActive || previous?.charging == true) {
                val delta = previous?.let { sample.odometerKm - it.odometerKm } ?: 0.0
                val elapsedFromCharge = sample.capturedAtMs -
                    (lastChargingAtMs ?: previous?.capturedAtMs ?: sample.capturedAtMs)

                // Count a positive increment across the observed cable-removal boundary only
                // when the previous online point was a charging point and the interval is short.
                if (previous?.charging == true && delta > 0.0) {
                    if (isPlausibleDistance(delta, sample.capturedAtMs - previous.capturedAtMs)) {
                        if (elapsedFromCharge > CHARGE_RESUME_WINDOW_MS) finish()
                        addMovement(previous, sample, delta)
                        chargeEndedAtMs = null
                    } else {
                        ignoredJumps++
                        chargeEndedAtMs = sample.capturedAtMs
                    }
                } else {
                    chargeEndedAtMs = sample.capturedAtMs
                }
                chargingActive = false
                lastChargingAtMs = null
                previousOnline = sample
                continue
            }

            if (previous == null) {
                previousOnline = sample
                continue
            }

            val elapsed = sample.capturedAtMs - previous.capturedAtMs
            if (elapsed > MAX_SAMPLE_GAP_MS) excludedGaps++

            val delta = sample.odometerKm - previous.odometerKm
            when {
                delta > 0.0 -> {
                    if (isPlausibleDistance(delta, elapsed)) {
                        if (chargeEndedAtMs != null &&
                            sample.capturedAtMs - chargeEndedAtMs!! > CHARGE_RESUME_WINDOW_MS
                        ) {
                            finish()
                        }
                        addMovement(previous, sample, delta)
                        chargeEndedAtMs = null
                    } else {
                        ignoredJumps++
                    }
                }
                delta == 0.0 -> {
                    val chargeEnd = chargeEndedAtMs
                    if (chargeEnd != null) {
                        if (sample.capturedAtMs - chargeEnd >= CHARGE_RESUME_WINDOW_MS) finish()
                    } else {
                        val last = lastMovement
                        if (last != null &&
                            sample.capturedAtMs - last.capturedAtMs >= STATIONARY_END_MS
                        ) finish()
                    }
                }
                else -> {
                    // An odometer rollback is an invalid reading, not a trip boundary.
                    val chargeEnd = chargeEndedAtMs
                    if (chargeEnd != null &&
                        sample.capturedAtMs - chargeEnd >= CHARGE_RESUME_WINDOW_MS
                    ) finish()
                }
            }
            previousOnline = sample
        }
        // Preserve the currently open trip for history/diagnostics, but mark it incomplete.
        finish(completed = false)

        val orderedTrips = trips.asReversed()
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
                    totalDistanceKm = dayTrips.sumOf { it.distanceKm },
                    totalObservedDurationMs = dayTrips.sumOf { it.observedDurationMs },
                    totalSocUsedPercent = dayTrips.sumOf { it.socUsedPercent },
                    averageSpeedKmh = dayTrips.mapNotNull {
                        it.averageSpeedKmh
                    }.takeIf { it.isNotEmpty() }?.average()
                )
            }
        return Report(
            orderedTrips, excludedGaps, ignoredJumps, samples.size,
            distanceToday, sinceLastCharge, dailySummaries, odometerIntervals
        )
    }

    /**
     * Builds one speed value for every completed 1 km odometer interval.
     * When telemetry is missing, the interval average is derived from the last and next trusted
     * odometer/time values. The first point after a gap starts a new visual segment.
     * Charging, rollback, and implausible odometer jumps still break the series.
     */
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
