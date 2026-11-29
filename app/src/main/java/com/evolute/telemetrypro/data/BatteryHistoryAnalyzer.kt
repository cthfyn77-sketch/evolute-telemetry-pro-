package com.evolute.telemetrypro.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** Immutable input row for battery analytics; source snapshots are never modified. */
data class BatteryHistorySample(
    val capturedAt: String,
    val soc: Double,
    val odometer: Double,
    val sensorsJson: String
)

internal object BatteryHistoryAnalyzer {
    data class Point(val at: Instant, val value: Double, val odometer: Double? = null)
    data class Metric(
        val path: String,
        val latest: Double,
        val min: Double,
        val max: Double,
        val samples: Int,
        val points: List<Point>,
        /** Net change from the first trusted reading to the latest reading in this period. */
        val change: Double
    )
    data class SocConsumption(val percentPer100Km: Double, val distanceKm: Double, val consumedPercent: Double)
    data class Report(
        val metrics: List<Metric>,
        val alerts: List<String>,
        val socConsumption: SocConsumption?
    )

    private val terms = listOf(
        "voltage", "volt", "temperature", "temp", "coolant", "cabin", "interior",
        "salon", "ambient", "outside", "outdoor", "climate", "hvac", "setpoint",
        "settemp", "targettemp", "desiredtemp", "airtemp", "soh", "stateofhealth",
        "batteryhealth", "current", "amp", "soc", "stateofcharge", "chargelevel"
    )

    fun analyze(history: List<BatteryHistorySample>): Report {
        val series = linkedMapOf<String, MutableList<Point>>()
        val socPath = history.asSequence()
            .map { extract(it.sensorsJson).keys.firstOrNull(::isSocPath) }
            .firstOrNull { it != null } ?: "SOC"

        history.forEach { sample ->
            val at = runCatching { Instant.parse(sample.capturedAt) }.getOrNull() ?: return@forEach
            val values = extract(sample.sensorsJson)
            values.forEach { (path, value) ->
                series.getOrPut(path) { mutableListOf() }.add(
                    Point(at, value, sample.odometer.takeIf { it.isFinite() && it >= 0.0 })
                )
            }
            if (values.keys.none(::isSocPath) && sample.soc.isFinite() && sample.soc in 0.0..100.0) {
                series.getOrPut(socPath) { mutableListOf() }.add(
                    Point(at, sample.soc, sample.odometer.takeIf { it.isFinite() && it >= 0.0 })
                )
            }
        }

        val alerts = mutableListOf<String>()
        val metrics = series.mapNotNull { (path, raw) ->
            val ordered = raw.sortedBy { it.at }
            if (ordered.isEmpty()) return@mapNotNull null
            val rejected = isolatedSpikeIndexes(ordered)
            rejected.forEach { i ->
                alerts += "$path: одиночный скачок ${fmt(ordered[i].value)} — исключён из графика как вероятная ошибка телеметрии"
            }
            val trusted = ordered.filterIndexed { i, _ -> i !in rejected }.ifEmpty { ordered }
            Metric(path, trusted.last().value, trusted.minOf { it.value },
                trusted.maxOf { it.value }, trusted.size, trusted,
                trusted.last().value - trusted.first().value)
        }.sortedWith(compareBy<Metric>({ metricPriority(it.path) }, { it.path.lowercase(Locale.ROOT) }))
        val socMetric = metrics.firstOrNull { isSocPath(it.path) }
        return Report(metrics, alerts.take(8), socMetric?.let(::calculateSocConsumption))
    }

    enum class MetricGroup { TRACTION_BATTERY, AUXILIARY_BATTERY, CLIMATE, OTHER }

    /** Classify by explicit sensor meaning; unknown signals stay separate instead of being guessed as battery data. */
    fun groupForPath(path: String): MetricGroup {
        val normalized = path.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        return when {
            normalized.contains("12vbattery") || normalized.contains("auxiliarybattery") ||
                normalized.contains("auxiliaryvoltage") || normalized.contains("lowvoltagebattery") ->
                MetricGroup.AUXILIARY_BATTERY
            isSocPath(path) || normalized.contains("tractionbattery") ||
                normalized.contains("packvoltage") || normalized.contains("packcurrent") ||
                normalized.contains("packtemp") || normalized.contains("batteryvoltage") ||
                normalized.contains("batterycurrent") || normalized.contains("batterytemp") ||
                normalized.contains("batteryhealth") || normalized.contains("stateofhealth") ||
                normalized.contains("soh") -> MetricGroup.TRACTION_BATTERY
            normalized.contains("cabin") || normalized.contains("interior") ||
                normalized.contains("salon") || normalized.contains("ambient") ||
                normalized.contains("outside") || normalized.contains("outdoor") ||
                normalized.contains("climate") || normalized.contains("hvac") ||
                normalized.contains("coolant") || normalized.contains("setpoint") ||
                normalized.contains("targettemp") || normalized.contains("desiredtemp") ->
                MetricGroup.CLIMATE
            else -> MetricGroup.OTHER
        }
    }

    /** Keep high-value battery indicators visible before the UI display limit is applied. */
    private fun metricPriority(path: String): Int {
        val normalized = path.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        return when {
            isSocPath(path) -> 0
            normalized.contains("tractionbatterytemp") || normalized.contains("batterytemp") ||
                normalized.contains("packtemp") -> 1
            normalized.contains("soh") || normalized.contains("stateofhealth") ||
                normalized.contains("batteryhealth") -> 2
            normalized.contains("12vbatteryvoltage") || normalized.contains("auxiliaryvoltage") -> 5
            normalized.contains("batteryvoltage") || normalized.contains("packvoltage") ||
                normalized.contains("voltage") -> 3
            normalized.contains("current") || normalized.contains("amp") -> 4
            else -> 10
        }
    }

    private fun isSocPath(path: String): Boolean =
        path.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
            .let { it.contains("soc") || it.contains("stateofcharge") || it.contains("chargelevel") }

    private fun isolatedSpikeIndexes(points: List<Point>): Set<Int> {
        val rejected = linkedSetOf<Int>()
        for (i in 1 until points.lastIndex) {
            val before = points[i - 1]
            val spike = points[i]
            val after = points[i + 1]
            if (Duration.between(before.at, spike.at) > Duration.ofMinutes(3) ||
                Duration.between(spike.at, after.at) > Duration.ofMinutes(3)) continue
            val baseline = before.value
            val deviates = abs(spike.value - baseline) >= max(abs(baseline) * 0.20, 1.0)
            val returns = abs(after.value - baseline) <= max(abs(baseline) * 0.05, 0.5)
            if (deviates && returns) rejected += i
        }
        return rejected
    }

    /** Estimate SOC consumed per 100 km only across short, forward-moving, discharge intervals. */
    private fun calculateSocConsumption(metric: Metric): SocConsumption? {
        var distanceKm = 0.0
        var consumedPercent = 0.0
        metric.points.zipWithNext().forEach { (before, after) ->
            val elapsed = Duration.between(before.at, after.at)
            val distance = (after.odometer ?: return@forEach) - (before.odometer ?: return@forEach)
            val socDrop = before.value - after.value
            if (elapsed.isNegative || elapsed.isZero || elapsed > Duration.ofMinutes(10)) return@forEach
            if (distance < 0.1 || distance > 25.0) return@forEach
            if (socDrop <= 0.0 || socDrop > 30.0) return@forEach
            distanceKm += distance
            consumedPercent += socDrop
        }
        if (distanceKm <= 0.0 || consumedPercent <= 0.0) return null
        return SocConsumption(consumedPercent / distanceKm * 100.0, distanceKm, consumedPercent)
    }

    fun hasTelemetryGap(points: List<Point>): Boolean =
        points.zipWithNext().any { Duration.between(it.first.at, it.second.at) > Duration.ofMinutes(10) }

    private fun extract(raw: String): Map<String, Double> {
        if (raw.isBlank()) return emptyMap()
        return try {
            val result = linkedMapOf<String, Double>()
            fun walk(value: Any?, path: String, depth: Int) {
                if (depth > 6 || result.size >= 300) return
                when (value) {
                    is JSONObject -> {
                        val keys = value.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            walk(value.opt(key), if (path.isEmpty()) key else "$path.$key", depth + 1)
                        }
                    }
                    is JSONArray -> for (i in 0 until minOf(value.length(), 12)) walk(value.opt(i), "$path[$i]", depth + 1)
                    null, JSONObject.NULL, is Boolean -> Unit
                    else -> {
                        val normalized = path.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
                        if (terms.any(normalized::contains)) {
                            val number = value.toString().removeSuffix("%").toDoubleOrNull()
                            if (number != null && number.isFinite()) result[path] = number
                        }
                    }
                }
            }
            walk(JSONObject(raw), "", 0)
            result
        } catch (_: Exception) { emptyMap() }
    }

    private fun fmt(value: Double) = String.format(Locale.US, "%.2f", value)
}
