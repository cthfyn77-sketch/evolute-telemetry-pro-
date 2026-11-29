package com.evolute.telemetrypro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evolute.telemetrypro.data.SocSample
import kotlin.math.abs

internal fun selectedSocHistoryIndex(
    samples: List<SocSample>,
    previouslySelected: SocSample?
): Int {
    if (samples.isEmpty()) return 0
    if (previouslySelected == null ||
        previouslySelected.capturedAtMs < samples.first().capturedAtMs ||
        previouslySelected.capturedAtMs > samples.last().capturedAtMs
    ) return samples.lastIndex
    return samples.indices.minWithOrNull(
        compareBy<Int> { index ->
            kotlin.math.abs(samples[index].capturedAtMs - previouslySelected.capturedAtMs)
        }.thenBy { index -> kotlin.math.abs(samples[index].soc - previouslySelected.soc) }
            .thenBy { index -> kotlin.math.abs(samples[index].odometer - previouslySelected.odometer) }
    ) ?: samples.lastIndex
}

internal fun socHistoryPointX(
    index: Int,
    capturedAtMs: Long,
    firstTime: Long,
    lastTime: Long,
    left: Float,
    right: Float,
    pointCount: Int,
    useIndexScale: Boolean
): Float {
    if (pointCount <= 1) return left
    val fraction = if (useIndexScale || lastTime <= firstTime) {
        index.coerceIn(0, pointCount - 1).toFloat() / (pointCount - 1).toFloat()
    } else {
        ((capturedAtMs - firstTime).toDouble() / (lastTime - firstTime).toDouble())
            .toFloat().coerceIn(0f, 1f)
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
            Text(
                if (loading) "Загрузка истории SOC…" else "За выбранный период измерений пока нет",
                color = Color(0xFF9FB0BA)
            )
        }
        return
    }
    val firstTime = samples.first().capturedAtMs
    val lastTime = samples.last().capturedAtMs
    val span = (lastTime - firstTime).coerceAtLeast(1L).toFloat()
    // Duplicate capture milliseconds are ordered by database row id. Use a
    // stable index axis for the whole series so coincident samples remain selectable.
    val useIndexScale = samples.zipWithNext().any { (a, b) ->
        b.capturedAtMs <= a.capturedAtMs
    }
    Row(Modifier.fillMaxWidth().height(238.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier.width(38.dp).fillMaxHeight().padding(vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            listOf("100%", "75%", "50%", "25%", "0%").forEach {
                Text(it, color = Color(0xFFB7C4CC), fontSize = 10.sp)
            }
        }
        Box(
            Modifier.width(9.dp).fillMaxHeight().padding(vertical = 8.dp)
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF43A047), Color(0xFFFFD740), Color(0xFFE53935))),
                    RoundedCornerShape(6.dp)
                )
        )
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Canvas(
                Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(samples) {
                        fun indexAt(xPosition: Float): Int {
                            val left = 2f
                            val right = (size.width - 3f).coerceAtLeast(left)
                            val boundedX = xPosition.coerceIn(left, right)
                            return samples.indices.minByOrNull { index ->
                                val pointX = socHistoryPointX(
                                    index, samples[index].capturedAtMs, firstTime, lastTime,
                                    left, right, samples.size, useIndexScale
                                )
                                abs(pointX - boundedX)
                            } ?: 0
                        }
                        detectTapGestures { onSelect(indexAt(it.x)) }
                    }
                    .pointerInput(samples) {
                        fun indexAt(xPosition: Float): Int {
                            val left = 2f
                            val right = (size.width - 3f).coerceAtLeast(left)
                            val boundedX = xPosition.coerceIn(left, right)
                            return samples.indices.minByOrNull { index ->
                                val pointX = socHistoryPointX(
                                    index, samples[index].capturedAtMs, firstTime, lastTime,
                                    left, right, samples.size, useIndexScale
                                )
                                abs(pointX - boundedX)
                            } ?: 0
                        }
                        detectHorizontalDragGestures(
                            onDragStart = { onSelect(indexAt(it.x)) },
                            onHorizontalDrag = { change, _ ->
                                onSelect(indexAt(change.position.x))
                                change.consume()
                            }
                        )
                    }
            ) {
                val left = 2f
                val right = size.width - 3f
                val top = 8f
                val bottom = size.height - 8f
                fun x(index: Int, time: Long) = socHistoryPointX(index, time, firstTime, lastTime, left, right, samples.size, useIndexScale)
                fun y(soc: Double) = bottom - (soc.coerceIn(0.0, 100.0).toFloat() / 100f) * (bottom - top)
                for (v in listOf(0, 25, 50, 75, 100)) {
                    val yy = y(v.toDouble())
                    drawLine(Color(0xFF78909C).copy(alpha = 0.22f), Offset(left, yy), Offset(right, yy), 1f)
                }
                for (i in 1 until samples.size) {
                    val a = samples[i - 1]
                    val b = samples[i]
                    drawLine(
                        color = socLevelColor((a.soc + b.soc) / 2.0),
                        start = Offset(x(i - 1, a.capturedAtMs), y(a.soc)),
                        end = Offset(x(i, b.capturedAtMs), y(b.soc)),
                        strokeWidth = 3.5f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        pathEffect = if (b.gapBefore) PathEffect.dashPathEffect(floatArrayOf(9f, 6f)) else null
                    )
                }
                val point = samples[selectedIndex.coerceIn(samples.indices)]
                val px = x(selectedIndex.coerceIn(samples.indices), point.capturedAtMs)
                val py = y(point.soc)
                drawLine(Color.White.copy(alpha = 0.65f), Offset(px, top), Offset(px, bottom), 1f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f)))
                drawCircle(Color.White, 7f, Offset(px, py))
                drawCircle(socLevelColor(point.soc), 4.5f, Offset(px, py))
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
