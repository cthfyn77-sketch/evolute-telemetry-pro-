package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Display-only energy estimates for the Battery tab.
 * Uses the established 52 kWh nominal pack assumption and only contiguous,
 * online, non-charging odometer/SOC intervals. It does not alter range logic.
 */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    const val MAX_SAMPLE_GAP_MS = 90_000L
    private const val MAX_INTERVAL_DISTANCE_KM = 5.0
    private const val MAX_ABS_SOC_CHANGE_PERCENT = 5.0
    private const val MAX_STATIONARY_MS = 5 * 60_000L
    private val MOSCOW = ZoneId.of("Europe/Moscow")

    data class Point(
        val distanceKm: Double,
        val consumptionKwhPer100Km: Double,
        val capturedAtMs: Long,
        val gapBefore: Boolean = false
    )

    data class Report(
        val averageKwhPer100Km: Double?,
        val todayKwhPer100Km: Double?,
        val sinceChargeKwhPer100Km: Double?,
        val tripPoints: List<Point>,
        val sinceChargePoints: List<Point>,
        val totalDistanceKm: Double,
        val todayDistanceKm: Double,
        val sinceChargeDistanceKm: Double?
    )

    private data class Totals(var distance: Double = 0.0, var socUsed: Double = 0.0) {
        fun add(distanceKm: Double, socDelta: Double) {
            distance += distanceKm
            socUsed += socDelta
        }
        fun consumption(): Double? =
            if (distance > 0.0 && socUsed > 0.0)
                socUsed * BATTERY_CAPACITY_KWH / distance
            else null
    }

    fun analyze(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = MOSCOW
    ): Report {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 &&
                    it.socPercent.isFinite() && it.socPercent in 0.0..100.0
            }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()

        val dayStart = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            .atStartOfDay(zoneId).toInstant().toEpochMilli()
        val lastChargeAt = samples.lastOrNull { it.charging }?.capturedAtMs
        val all = Totals()
        val today = Totals()
        val sinceCharge = Totals()
        val tripPoints = mutableListOf<Point>()
        val chargePoints = mutableListOf<Point>()

        var tripDistance = 0.0
        var tripSocUsed = 0.0
        var chargeDistance = 0.0
        var chargeSocUsed = 0.0
        var breakPending = false

        for ((previous, current) in samples.zipWithNext()) {
            val elapsed = current.capturedAtMs - previous.capturedAtMs
            val deltaKm = current.odometerKm - previous.odometerKm
            val deltaSoc = previous.socPercent - current.socPercent
            val continuityOk = elapsed in 1..MAX_SAMPLE_GAP_MS &&
                previous.online && current.online &&
                !previous.charging && !current.charging &&
                deltaKm >= 0.0 && deltaKm <= MAX_INTERVAL_DISTANCE_KM &&
                abs(deltaSoc) <= MAX_ABS_SOC_CHANGE_PERCENT

            if (!continuityOk) {
                if (elapsed > MAX_SAMPLE_GAP_MS || !previous.online || !current.online ||
                    previous.charging || current.charging || deltaKm < 0.0 ||
                    deltaKm > MAX_INTERVAL_DISTANCE_KM || abs(deltaSoc) > MAX_ABS_SOC_CHANGE_PERCENT
                ) {
                    tripDistance = 0.0
                    tripSocUsed = 0.0
                    tripPoints.clear()
                    breakPending = true
                }
                continue
            }

            if (deltaKm <= 0.0) {
                if (elapsed > MAX_STATIONARY_MS) {
                    tripDistance = 0.0
                    tripSocUsed = 0.0
                    tripPoints.clear()
                    breakPending = true
                }
                continue
            }

            all.add(deltaKm, deltaSoc)
            if (previous.capturedAtMs >= dayStart && current.capturedAtMs <= nowMs) {
                today.add(deltaKm, deltaSoc)
            }
            if (lastChargeAt != null && previous.capturedAtMs >= lastChargeAt) {
                sinceCharge.add(deltaKm, deltaSoc)
                chargeDistance += deltaKm
                chargeSocUsed += deltaSoc
                val average = if (chargeDistance > 0.0)
                    (chargeSocUsed * BATTERY_CAPACITY_KWH / chargeDistance).coerceAtLeast(0.0)
                else 0.0
                chargePoints += Point(chargeDistance, average, current.capturedAtMs, breakPending)
            }

            tripDistance += deltaKm
            tripSocUsed += deltaSoc
            val tripAverage = if (tripDistance > 0.0)
                (tripSocUsed * BATTERY_CAPACITY_KWH / tripDistance).coerceAtLeast(0.0)
            else 0.0
            tripPoints += Point(tripDistance, tripAverage, current.capturedAtMs, breakPending)
            breakPending = false
        }

        return Report(
            averageKwhPer100Km = all.consumption(),
            todayKwhPer100Km = today.consumption(),
            sinceChargeKwhPer100Km = sinceCharge.consumption(),
            tripPoints = tripPoints,
            sinceChargePoints = chargePoints,
            totalDistanceKm = all.distance,
            todayDistanceKm = today.distance,
            sinceChargeDistanceKm = lastChargeAt?.let { sinceCharge.distance }
        )
    }
}
