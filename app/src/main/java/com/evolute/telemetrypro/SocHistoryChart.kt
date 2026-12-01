package com.evolute.telemetrypro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evolute.telemetrypro.data.SocSample
import com.evolute.telemetrypro.data.ChargingTimelineAnalyzer

internal fun selectedSocHistoryIndex(samples: List<SocSample>, previouslySelected: SocSample?): Int {
    if (samples.isEmpty()) return 0
    if (previouslySelected == null ||
        previouslySelected.capturedAtMs < samples.first().capturedAtMs ||
        previouslySelected.capturedAtMs > samples.last().capturedAtMs) return samples.lastIndex
    return samples.indices.minWithOrNull(
        compareBy<Int> { index -> kotlin.math.abs(samples[index].capturedAtMs - previouslySelected.capturedAtMs) }
            .thenBy { index -> kotlin.math.abs(samples[index].soc - previouslySelected.soc) }
            .thenBy { index -> kotlin.math.abs(samples[index].odometer - previouslySelected.odometer) }
    ) ?: samples.lastIndex
}

internal fun socHistoryPointX(
    index: Int, capturedAtMs: Long, firstTime: Long, lastTime: Long,
    left: Float, right: Float, pointCount: Int, useIndexScale: Boolean
): Float {
    if (pointCount <= 1) return left
    val fraction = if (useIndexScale || lastTime <= firstTime) {
        index.coerceIn(0, pointCount - 1).toFloat() / (pointCount - 1).toFloat()
    } else {
        ((capturedAtMs - firstTime).toDouble() / (lastTime - firstTime).toDouble()).toFloat().coerceIn(0f, 1f)
    }
    return left + fraction * (right - left)
}

private fun socLevelColor(soc: Double): Color {
    val value = (soc.coerceIn(0.0, 100.0) / 100.0).toFloat()
    return if (value <= 0.5f) {
        androidx.compose.ui.graphics.lerp(Color(0xFFE53935), Color(0xFFFFD740), value * 2f)
    } else {
        androidx.compose.ui.graphics.lerp(Color(0xFFFFD740), Color(0xFF43A047), (value - 0.5f) * 2f)
    }
}

@Composable
internal fun SocHistoryChart(
    samples: List<SocSample>,
    chargingTimeline: ChargingTimelineAnalyzer.Timeline = ChargingTimelineAnalyzer.Timeline.empty(),
    selectedIndex: Int,
    loading: Boolean = false,
    onSelect: (Int) -> Unit
) {
    if (samples.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(238.dp), contentAlignment = Alignment.Center) {
            Text(if (loading) "Загрузка истории SOC…" else "За выбранный период измерений пока нет",
                color = Color(0xFF9FB0BA))
        }
        return
    }
    val firstTime = samples.first().capturedAtMs
    val lastTime = samples.last().capturedAtMs
    val span = (lastTime - firstTime).coerceAtLeast(1L).toFloat()
    val useIndexScale = samples.zipWithNext().any { (a, b) -> b.capturedAtMs <= a.capturedAtMs }
    Column(Modifier.fillMaxWidth().height(220.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("Заряд SOC", color = Color.White, fontSize = 14.sp)
            Text(String.format(java.util.Locale("ru", "RU"), "%.1f%%", samples.last().soc),
                color = socLevelColor(samples.last().soc), fontSize = 15.sp, maxLines = 1)
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Column(Modifier.width(38.dp).fillMaxHeight().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            listOf("100%", "75%", "50%", "25%", "0%").forEach {
                Text(it, color = Color(0xFFB7C4CC), fontSize = 10.sp)
            }
        }
        Box(Modifier.width(3.dp).fillMaxHeight().padding(vertical = 8.dp)
            .background(Brush.verticalGradient(listOf(Color(0xFF43A047), Color(0xFFFFD740), Color(0xFFE53935))),
                RoundedCornerShape(2.dp)))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Canvas(Modifier.weight(1f).fillMaxWidth()) {
                val left = 2f
                val right = size.width - 3f
                val top = 8f
                val bottom = size.height - 8f
                fun x(index: Int, time: Long) =
                    socHistoryPointX(index, time, firstTime, lastTime, left, right, samples.size, useIndexScale)
                fun y(soc: Double) = bottom - (soc.coerceIn(0.0, 100.0).toFloat() / 100f) * (bottom - top)
                fun eventX(atMs: Long): Float {
                    val fraction = ((atMs - firstTime).toDouble() / (lastTime - firstTime).coerceAtLeast(1L).toDouble())
                        .toFloat().coerceIn(0f, 1f)
                    return left + fraction * (right - left)
                }
                chargingTimeline.periods.forEach { period ->
                    val startX = eventX(period.startedAtMs)
                    val endX = eventX(period.endedAtMs).coerceAtLeast(startX + 3.dp.toPx())
                    drawRect(
                        color = Color(0xFF35C978).copy(alpha = 0.14f),
                        topLeft = Offset(startX, top),
                        size = androidx.compose.ui.geometry.Size((endX - startX).coerceAtMost(right - startX), bottom - top)
                    )
                }
                for (v in listOf(0, 25, 50, 75, 100)) {
                    val yy = y(v.toDouble())
                    drawLine(Color(0xFF78909C).copy(alpha = 0.22f), Offset(left, yy), Offset(right, yy), 1f)
                }
                for (i in 1 until samples.size) {
                    val a = samples[i - 1]
                    val b = samples[i]
                    val p0 = Offset(x(i - 1, a.capturedAtMs), y(a.soc))
                    val p1 = Offset(x(i, b.capturedAtMs), y(b.soc))
                    val path = Path().apply {
                        moveTo(p0.x, p0.y)
                        val mid = (p0.x + p1.x) / 2f
                        cubicTo(mid, p0.y, mid, p1.y, p1.x, p1.y)
                    }
                    drawPath(path,
                        Brush.linearGradient(listOf(socLevelColor(a.soc), socLevelColor(b.soc)), p0, p1),
                        style = Stroke(width = 3.5f, cap = StrokeCap.Round,
                            pathEffect = if (b.gapBefore) PathEffect.dashPathEffect(floatArrayOf(9f, 6f)) else null))
                }
                chargingTimeline.events.forEachIndexed { index, event ->
                    val color = when (event.type) {
                        ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED -> Color(0xFF42B8D5)
                        ChargingTimelineAnalyzer.EventType.CHARGING_STARTED -> Color(0xFF35C978)
                        ChargingTimelineAnalyzer.EventType.CHARGING_ENDED -> Color(0xFFFFB74D)
                    }
                    val px = eventX(event.atMs)
                    drawLine(
                        color = color.copy(alpha = 0.9f),
                        start = Offset(px, top),
                        end = Offset(px, bottom),
                        strokeWidth = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
                    )
                    drawCircle(color, radius = 4.dp.toPx(), center = Offset(px, top + 5.dp.toPx() + (index % 2) * 7.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val fmt = java.time.format.DateTimeFormatter.ofPattern(
                    if (span < 2 * 86_400_000f) "HH:mm" else "dd.MM"
                ).withZone(java.time.ZoneId.systemDefault())
                Text(fmt.format(java.time.Instant.ofEpochMilli(firstTime)), color = Color(0xFF9FB0BA), fontSize = 9.sp)
                Text(fmt.format(java.time.Instant.ofEpochMilli(lastTime)), color = Color(0xFF9FB0BA), fontSize = 9.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                ChargingEventLegend(Color(0xFF42B8D5), "Подключение кабеля")
                ChargingEventLegend(Color(0xFF35C978), "Начало зарядки")
                ChargingEventLegend(Color(0xFFFFB74D), "Окончание")
            }
        }
        }
    }
}

@Composable
private fun ChargingEventLegend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Canvas(Modifier.size(6.dp)) { drawCircle(color) }
        Text(label, color = Color(0xFF9FB0BA), fontSize = 8.sp, maxLines = 1)
    }
}
