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
    selectedIndex: Int,
    loading: Boolean = false,
    onSelect: (Int) -> Unit
) {
    if (samples.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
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
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val fmt = java.time.format.DateTimeFormatter.ofPattern(
                    if (span < 2 * 86_400_000f) "HH:mm" else "dd.MM"
                ).withZone(java.time.ZoneId.systemDefault())
                Text(fmt.format(java.time.Instant.ofEpochMilli(firstTime)), color = Color(0xFF9FB0BA), fontSize = 9.sp)
                Text(fmt.format(java.time.Instant.ofEpochMilli(lastTime)), color = Color(0xFF9FB0BA), fontSize = 9.sp)
            }
        }
        }
    }
}
