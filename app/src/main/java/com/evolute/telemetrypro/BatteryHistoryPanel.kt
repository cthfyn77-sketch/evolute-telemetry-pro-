package com.evolute.telemetrypro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evolute.telemetrypro.data.BatteryHistoryAnalyzer
import java.time.Duration

private val BatteryPanel = Color(0xFF1B2933)
private val BatteryAccent = Color(0xFF28D7D0)
private val BatteryMuted = Color(0xFF9FB0BA)

/** User-facing metric names; the original telemetry path remains visible as a source label. */
private fun batteryMetricTitle(path: String): String {
    val leaf = path.substringAfterLast('.').substringBefore('[')
    val normalized = leaf.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
    val full = path.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
    return when {
        normalized in setOf("soc", "stateofcharge", "chargelevel") ||
            full.endsWith("stateofcharge") || full.endsWith("chargelevel") -> "Уровень заряда"
        normalized.contains("12vbatteryvoltage") || normalized in setOf("auxiliaryvoltage", "lowvoltage") -> "Напряжение АКБ"
        normalized.contains("auxiliarybattery") || normalized.contains("lowvoltagebattery") -> "Заряд АКБ"
        normalized.contains("batteryhealth") || normalized.contains("stateofhealth") || normalized == "soh" -> "Состояние батареи (SOH)"
        normalized.contains("tractionbatterytemp") || normalized.contains("batterytemp") || normalized.contains("packtemp") -> "Температура батареи"
        normalized.contains("batteryvoltage") || normalized.contains("packvoltage") -> "Напряжение батареи"
        normalized.contains("batterycurrent") || normalized.contains("packcurrent") -> "Ток батареи"
        normalized.contains("batterypower") || normalized.contains("packpower") -> "Мощность батареи"
        normalized.contains("outside") || normalized.contains("outdoor") || normalized.contains("ambient") -> "Температура снаружи"
        normalized.contains("cabin") || normalized.contains("interior") || normalized.contains("salon") -> "Температура в салоне"
        normalized.contains("coolant") -> "Температура охлаждающей жидкости"
        normalized.contains("setpoint") || normalized.contains("targettemp") || normalized.contains("desiredtemp") -> "Установленная температура климата"
        else -> leaf.replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .replace('_', ' ').replace('-', ' ').replace(Regex("\\\\s+"), " ")
            .trim().ifBlank { path }
    }
}

@Composable
internal fun BatteryHistoryPanel(
    report: BatteryHistoryAnalyzer.Report?,
    periodMs: Long?,
    onPeriodChange: (Long?) -> Unit,
    loading: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("История аккумулятора", color = BatteryAccent, fontSize = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("24 ч" to 86_400_000L, "7 дней" to 604_800_000L, "30 дней" to 2_592_000_000L, "Всё" to null)
                .forEach { (label, value) ->
                    FilterChip(
                        selected = periodMs == value,
                        onClick = { onPeriodChange(value) },
                        label = { Text(label, fontSize = 10.sp) }
                    )
                }
        }
        if (loading) Text("Загружаем историю…", color = BatteryMuted)
        val metrics = report?.metrics.orEmpty()
        if (metrics.isEmpty() && !loading) {
            Text("Пока недостаточно сохранённых числовых показаний батареи для графиков.", color = BatteryMuted)
        }
        listOf(
            BatteryHistoryAnalyzer.MetricGroup.TRACTION_BATTERY to "Тяговая батарея",
            BatteryHistoryAnalyzer.MetricGroup.AUXILIARY_BATTERY to "АКБ",
            BatteryHistoryAnalyzer.MetricGroup.CLIMATE to "Температура и климат",
            BatteryHistoryAnalyzer.MetricGroup.OTHER to "Прочие датчики"
        ).forEach { (group, title) ->
            val groupedMetrics = metrics.filter { BatteryHistoryAnalyzer.groupForPath(it.path) == group }
            if (groupedMetrics.isNotEmpty()) {
                Text(title, color = BatteryAccent, fontSize = 15.sp)
                groupedMetrics.take(10).forEach { metric ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = BatteryPanel)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(batteryMetricTitle(metric.path), color = Color.White, fontSize = 14.sp)\n                            Text("Источник: ${metric.path}", color = BatteryMuted, fontSize = 10.sp)
                            Text("Сейчас: ${"%.2f".format(metric.latest)}", color = Color.White, fontSize = 21.sp)
                            Text("Мин. ${"%.2f".format(metric.min)}  •  Макс. ${"%.2f".format(metric.max)}  •  ${metric.samples} замеров",
                                color = BatteryMuted, fontSize = 11.sp)
                            val changeSign = if (metric.change > 0.0) "+" else ""
                            Text("Изменение за период: $changeSign${"%.2f".format(metric.change)}",
                                color = if (metric.change == 0.0) BatteryMuted else BatteryAccent, fontSize = 11.sp)
                            BatteryMetricGraph(metric.points, fixedVoltageScale =
                                metric.path.lowercase().replace(Regex("[^a-z0-9]"), "").contains("12vbatteryvoltage"))
                            if (BatteryHistoryAnalyzer.hasTelemetryGap(metric.points)) {
                                Text("Есть пропуски телеметрии — линии на графике не соединяются через разрыв",
                                    color = BatteryMuted, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
        report?.alerts?.takeIf { it.isNotEmpty() }?.let { alerts ->
            Card(colors = CardDefaults.cardColors(containerColor = BatteryPanel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Качество данных", color = BatteryAccent)
                    alerts.forEach { Text(it, color = BatteryMuted, fontSize = 11.sp) }
                }
            }
        }
        if (report != null && report.metrics.isNotEmpty() && report.alerts.isEmpty()) {
            Text("Одиночных скачков, соответствующих критериям фильтрации, не обнаружено.",
                color = BatteryMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun BatteryMetricGraph(
    points: List<BatteryHistoryAnalyzer.Point>,
    fixedVoltageScale: Boolean
) {
    val chartHeight = 144.dp
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (fixedVoltageScale) {
            Column(
                modifier = Modifier.height(chartHeight).width(28.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                (17 downTo 9).forEach { tick ->
                    Text("$tick", color = BatteryMuted, fontSize = 9.sp, maxLines = 1)
                }
            }
        }
        Canvas(
            Modifier.weight(1f).height(chartHeight)
                .background(Color(0xFF14212A), RoundedCornerShape(10.dp))
        ) {
            if (points.isEmpty()) return@Canvas
            val minValue = if (fixedVoltageScale) 9.0 else points.minOf { it.value }
            val maxValue = if (fixedVoltageScale) 17.0 else points.maxOf { it.value }
            val span = (maxValue - minValue).coerceAtLeast(0.001)
            val first = points.first().at.toEpochMilli().toDouble()
            val timeSpan = (points.last().at.toEpochMilli().toDouble() - first).coerceAtLeast(1.0)
            val left = 8.dp.toPx()
            val right = size.width - 8.dp.toPx()
            val top = 8.dp.toPx()
            val bottom = size.height - 8.dp.toPx()

            if (fixedVoltageScale) {
                for (tick in 9..17) {
                    val y = bottom - ((tick - minValue) / span).toFloat() * (bottom - top)
                    drawLine(
                        color = BatteryMuted.copy(alpha = 0.18f),
                        start = androidx.compose.ui.geometry.Offset(left, y),
                        end = androidx.compose.ui.geometry.Offset(right, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            val path = Path()
            points.forEachIndexed { index, point ->
                val x = left + ((point.at.toEpochMilli() - first) / timeSpan).toFloat() * (right - left)
                val y = bottom - ((point.value - minValue) / span).toFloat() * (bottom - top)
                val gap = index > 0 && Duration.between(points[index - 1].at, point.at).seconds > 600
                if (index == 0 || gap) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, BatteryAccent, style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 2.dp.toPx(), cap = StrokeCap.Round
            ))
        }
    }
}
