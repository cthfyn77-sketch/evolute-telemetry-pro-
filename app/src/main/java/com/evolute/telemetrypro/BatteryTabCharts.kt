package com.evolute.telemetrypro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evolute.telemetrypro.data.BatteryConsumptionAnalyzer
import com.evolute.telemetrypro.data.BatteryHistoryAnalyzer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil

private val TabPanel = Color(0xFF1B2933)
private val TabMuted = Color(0xFF9FB0BA)
private data class ChartPoint(val x: Float, val y: Float, val time: Long, val gap: Boolean = false, val estimated: Boolean = false)

@Composable
internal fun BatteryConsumptionTiles(report: BatteryConsumptionAnalyzer.Report?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        ConsumptionTile("СРЕДНИЙ РАСХОД", report?.averageKwhPer100Km, Modifier.weight(1f))
        ConsumptionTile("ЗА ДЕНЬ", report?.todayKwhPer100Km, Modifier.weight(1f))
        ConsumptionTile("С ПОСЛЕДНЕЙ ЗАРЯДКИ", report?.sinceChargeKwhPer100Km, Modifier.weight(1f))
    }
}

@Composable
private fun ConsumptionTile(title: String, value: Double?, modifier: Modifier) {
    Card(modifier.height(104.dp), shape = RoundedCornerShape(15.dp),
        colors = CardDefaults.cardColors(containerColor = TabPanel)) {
        Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = Color(0xFF16A34A), fontSize = 9.sp, lineHeight = 11.sp, minLines = 2)
            Text(value?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                String.format(java.util.Locale("ru", "RU"), "%.1f", it)
            } ?: "—", color = value?.takeIf { it.isFinite() && it >= 0.0 }?.let { consumptionColor(it.toFloat()) } ?: Color.White, fontSize = 19.sp, maxLines = 1)
            Text("кВт·ч/100 км", color = TabMuted, fontSize = 8.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun BatteryTabPeriodSelector(periodMs: Long?, onPeriodChange: (Long?) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf("24 ч" to 86_400_000L, "7 дней" to 604_800_000L,
            "30 дней" to 2_592_000_000L, "Всё" to null).forEach { (label, value) ->
            FilterChip(selected = periodMs == value, onClick = { onPeriodChange(value) },
                label = { Text(label, fontSize = 10.sp) })
        }
    }
}

@Composable
internal fun BatteryTemperatureHistoryChart(points: List<BatteryHistoryAnalyzer.Point>) {
    if (points.isEmpty()) { EmptyChart("Температура батареи", "Нет измерений температуры батареи"); return }
    MetricChart("Температура батареи",
        points.mapIndexed { index, point -> ChartPoint(index.toFloat(), point.value.toFloat(), point.at.toEpochMilli()) },
        -10f, 24f, listOf("-10°", "7°", "24°"),
        listOf(Color(0xFFE7D64A), Color(0xFF42B8D5), Color(0xFF2878D0)),
        true,
        colorFor = ::tempColor,
        headerValue = String.format(java.util.Locale("ru", "RU"), "%.1f °C", points.last().value),
        headerColor = tempColor(points.last().value.toFloat()))
}

@Composable
internal fun BatteryConsumptionHistoryChart(title: String, points: List<BatteryConsumptionAnalyzer.Point>) {
    if (points.isEmpty()) {
        EmptyChart(title, if (title == "Расход за поездку") "Текущая поездка появится после начала движения" else "Недостаточно достоверных данных для графика")
        return
    }
    // Point.distanceKm is already measured from the beginning of the trip.
    // Do not rebase to the first SOC observation: that would hide distance driven
    // before the first accepted SOC delta (for example 11 km of a 13 km trip).
    val chartPoints = points.map { ChartPoint(it.distanceKm.toFloat(),
        it.consumptionKwhPer100Km.toFloat(), it.capturedAtMs, it.gapBefore, it.estimated) }
    val lastMeasuredPoint = points.lastOrNull { !it.estimated }
    val upper = (ceil(chartPoints.maxOf { it.y }.coerceAtLeast(30f) / 10f) * 10f).coerceAtMost(100f)
    MetricChart(title, chartPoints, 0f, upper,
        listOf("0", (upper / 2f).toInt().toString(), upper.toInt().toString()),
        listOf(Color(0xFFDC2626), Color(0xFFEAB308), Color(0xFF16A34A)),
        true, listOf("0 км", "${chartPoints.last().x.toInt()} км"),
        colorFor = ::consumptionColor,
        headerValue = lastMeasuredPoint?.let {
            String.format(java.util.Locale("ru", "RU"), "%.1f кВт·ч/100 км", it.consumptionKwhPer100Km)
        } ?: "—",
        headerColor = lastMeasuredPoint?.let { consumptionColor(it.consumptionKwhPer100Km.toFloat()) } ?: Color.White,
        kilometerGrid = title == "Расход за поездку")
}

@Composable
internal fun BatteryVoltageHistoryChart(
    points: List<BatteryHistoryAnalyzer.Point>, selectedIndex: Int, onSelect: (Int) -> Unit
) {
    if (points.isEmpty()) { EmptyChart("Напряжение АКБ", "Нет измерений напряжения АКБ"); return }
    val safeIndex = selectedIndex.coerceIn(points.indices)
    val selected = points[safeIndex]
    val latest = points.last()
    val stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")
        .withZone(ZoneId.systemDefault()).format(latest.at)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Напряжение АКБ", color = Color.White, fontSize = 15.sp)
            Text(String.format(java.util.Locale("ru", "RU"), "%.2f В", latest.value),
                color = voltageColor(latest.value.toFloat()), fontSize = 15.sp, maxLines = 1)
        }
        Text(stamp, color = TabMuted, fontSize = 10.sp)
        MetricChart(null, points.mapIndexed { index, point -> ChartPoint(index.toFloat(), point.value.toFloat(), point.at.toEpochMilli()) },
            11.5f, 15f, listOf("11,5", "13,25", "15"),
            listOf(Color(0xFFE53935), Color(0xFF35B86B), Color(0xFFE53935)),
            true, selectedIndex = safeIndex, onSelect = onSelect, colorFor = ::voltageColor,
            gradientStops = listOf(0f to Color(0xFFE53935), (0.8f / 3.5f) to Color(0xFF35B86B),
                (2.5f / 3.5f) to Color(0xFF35B86B), 1f to Color(0xFFE53935)))
    }
}

@Composable
private fun EmptyChart(title: String, message: String) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = TabPanel)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            Text(message, color = TabMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun MetricChart(
    title: String?,
    points: List<ChartPoint>,
    minimum: Float,
    maximum: Float,
    ticks: List<String>,
    palette: List<Color>,
    smooth: Boolean,
    xLabels: List<String>? = null,
    selectedIndex: Int? = null,
    onSelect: ((Int) -> Unit)? = null,
    colorFor: (Float) -> Color,
    gradientStops: List<Pair<Float, Color>>? = null,
    headerValue: String? = null,
    headerColor: Color? = null,
    kilometerGrid: Boolean = false
) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = TabPanel)) {
        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (title != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = Color.White, fontSize = 15.sp, maxLines = 1)
                    headerValue?.let {
                        Text(it, color = headerColor ?: Color.White, fontSize = 15.sp, maxLines = 1)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(154.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.width(34.dp).fillMaxHeight().padding(vertical = 7.dp),
                    verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                    ticks.asReversed().forEach { Text(it, color = TabMuted, fontSize = 9.sp, maxLines = 1) }
                }
                Box(Modifier.width(3.dp).fillMaxHeight().padding(vertical = 7.dp)
                    .background(Brush.verticalGradient(*(gradientStops?.toTypedArray() ?: palette.mapIndexed { index, color ->
                        (index.toFloat() / (palette.size - 1).coerceAtLeast(1)) to color
                    }.toTypedArray())), RoundedCornerShape(2.dp)))
                Canvas(Modifier.weight(1f).fillMaxHeight()
                    .background(Color(0xFF14212A), RoundedCornerShape(9.dp))
                    .then(if (onSelect != null) Modifier.pointerInput(points) {
                        detectTapGestures { tap ->
                            val left = 5f
                            val right = (size.width - 5f).coerceAtLeast(left)
                            val first = points.first().x
                            val span = (points.last().x - first).takeIf { it > 0f } ?: 1f
                            val index = points.indices.minByOrNull { i ->
                                abs((left + ((points[i].x - first) / span).coerceIn(0f, 1f) * (right - left)) - tap.x)
                            } ?: 0
                            onSelect(index)
                        }
                    } else Modifier)
                ) {
                    val left = 5f
                    val right = size.width - 5f
                    val top = 7.dp.toPx()
                    val bottom = size.height - 7.dp.toPx()
                    val spanY = (maximum - minimum).coerceAtLeast(0.001f)
                    fun y(v: Float) = bottom - ((v.coerceIn(minimum, maximum) - minimum) / spanY) * (bottom - top)
                    val firstX = points.first().x
                    val spanX = (points.last().x - firstX).takeIf { it > 0f } ?: 1f
                    fun x(i: Int) = if (points.size <= 1) left else
                        left + ((points[i].x - firstX) / spanX).coerceIn(0f, 1f) * (right - left)
                    for (i in ticks.indices) {
                        val fraction = if (ticks.size <= 1) 0f else i.toFloat() / (ticks.size - 1).toFloat()
                        val yy = top + (bottom - top) * fraction
                        drawLine(Color(0xFF78909C).copy(alpha = 0.22f), Offset(left, yy), Offset(right, yy), 1f)
                    }
                    if (kilometerGrid && points.isNotEmpty()) {
                        val lastKilometre = points.last().x.toInt()
                        for (kilometre in 1..lastKilometre) {
                            val px = left + ((kilometre.toFloat() - firstX) / spanX).coerceIn(0f, 1f) * (right - left)
                            drawLine(Color(0xFF78909C).copy(alpha = 0.14f),
                                Offset(px, top), Offset(px, bottom), 0.8f)
                        }
                    }
                    for (i in 1 until points.size) {
                        val a = points[i - 1]
                        val b = points[i]
                        val p0 = Offset(x(i - 1), y(a.y))
                        val p1 = Offset(x(i), y(b.y))
                        val path = Path().apply {
                            moveTo(p0.x, p0.y)
                            if (smooth) {
                                val mid = (p0.x + p1.x) / 2f
                                cubicTo(mid, p0.y, mid, p1.y, p1.x, p1.y)
                            } else lineTo(p1.x, p1.y)
                        }
                        drawPath(path, Brush.linearGradient(listOf(colorFor(a.y), colorFor(b.y)), p0, p1),
                            style = Stroke(width = 3f, cap = if (smooth) StrokeCap.Round else StrokeCap.Butt,
                                pathEffect = if (a.estimated || b.estimated || b.gap || b.time - a.time > 600_000L)
                                    PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null))
                    }
                    selectedIndex?.let { raw ->
                        val index = raw.coerceIn(points.indices)
                        val px = x(index)
                        val py = y(points[index].y)
                        drawLine(Color.White.copy(alpha = 0.55f), Offset(px, top), Offset(px, bottom), 1f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f)))
                        drawCircle(Color.White, 6f, Offset(px, py))
                        drawCircle(colorFor(points[index].y), 3.5f, Offset(px, py))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val labels = xLabels ?: listOf(chartTime(points.first().time), chartTime(points.last().time))
                Text(labels.first(), color = TabMuted, fontSize = 9.sp)
                Text(labels.last(), color = TabMuted, fontSize = 9.sp)
            }
        }
    }
}

private fun chartTime(ms: Long): String =
    DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(ms))

private fun tempColor(value: Float): Color =
    androidx.compose.ui.graphics.lerp(Color(0xFF2878D0), Color(0xFFE7D64A),
        ((value + 10f) / 34f).coerceIn(0f, 1f))

internal fun consumptionColor(value: Float): Color =
    androidx.compose.ui.graphics.lerp(Color(0xFF16A34A), Color(0xFFDC2626),
        ((value - 14f) / 12f).coerceIn(0f, 1f))

private fun voltageColor(value: Float): Color = when {
    value <= 12.5f -> androidx.compose.ui.graphics.lerp(Color(0xFFE53935), Color(0xFF35B86B),
        ((value - 11.5f) / 1f).coerceIn(0f, 1f))
    value <= 14.2f -> Color(0xFF35B86B)
    else -> androidx.compose.ui.graphics.lerp(Color(0xFF35B86B), Color(0xFFE53935),
        ((value - 14.2f) / 0.8f).coerceIn(0f, 1f))
}
