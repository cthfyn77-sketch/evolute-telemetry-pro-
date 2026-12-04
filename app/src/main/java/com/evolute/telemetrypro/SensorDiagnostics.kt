package com.evolute.telemetrypro

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evolute.telemetrypro.data.SensorDiagnosticPoint
import java.time.Instant

object SensorDiagnosticsCsv {
    private fun cell(value: String): String {
        val escaped = value.replace("\"", "\"\"")
        return if (escaped.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"$escaped\"" else escaped
    }

    /** UTF-8 BOM and semicolon delimiter make the file open cleanly in Russian Excel. */
    fun build(points: List<SensorDiagnosticPoint>): String = buildString {
        append('\uFEFF')
        append("captured_at_utc;captured_at_ms;soc_percent;odometer_km;online;ready;charging;sensor_key;sensor_value\r\n")
        points.forEach { point ->
            val columns = listOf(
                Instant.ofEpochMilli(point.capturedAtMs).toString(),
                point.capturedAtMs.toString(),
                point.socPercent.toString(),
                point.odometerKm.toString(),
                point.online.toString(),
                point.ready?.toString().orEmpty(),
                point.charging.toString(),
                point.sensorKey,
                point.sensorValue
            )
            append(columns.joinToString(";") { cell(it) })
            append("\r\n")
        }
    }
}

@Composable
fun SensorDiagnosticsScreen(
    sensors: Map<String, String>?,
    capturedAtMs: Long?,
    onExportCsv: () -> Unit
) {
    // The parent tab container already owns vertical scrolling. Do not nest another
// scrollable modifier in this screen; this file is shared with the fix PR branch.
    // verticalScroll here: Compose measures the child with an unbounded height and
    // throws IllegalStateException when this tab is opened.
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Технические датчики", color = Color(0xFF28D7D0), fontSize = 17.sp)
        Text(
            "Все поля последнего сохранённого снимка EVACONNECT. Неизвестные ключи не фильтруются и не получают выдуманных единиц измерения.",
            color = Color(0xFF9FB0BA),
            fontSize = 11.sp
        )
        Button(onClick = onExportCsv, modifier = Modifier.fillMaxWidth()) {
            Text("Выгрузить всю историю датчиков в CSV")
        }
        Text(
            "В CSV попадут до 100 000 сохранённых снимков, включая координаты автомобиля, если они присутствуют в телеметрии.",
            color = Color(0xFF9FB0BA),
            fontSize = 10.sp
        )
        val stamp = capturedAtMs?.let { Instant.ofEpochMilli(it).toString() } ?: "нет снимков"
        Text("Последний снимок: $stamp", color = Color.White, fontSize = 11.sp)
        val entries = sensors?.toSortedMap()?.entries
        if (entries.isNullOrEmpty()) {
            Text("Датчики пока не получены", color = Color(0xFF9FB0BA))
        } else {
            Text("Полей: " + entries.size, color = Color(0xFF9FB0BA), fontSize = 11.sp)
            entries.forEach { entry ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2933))
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(entry.key, color = Color(0xFF28D7D0), fontSize = 12.sp)
                        Spacer(Modifier.height(3.dp))
                        Text(entry.value, color = Color.White, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
