package com.evolute.telemetrypro.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant

class SnapshotDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "evolute_telemetry_pro.sqlite", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE samples(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            captured_at TEXT NOT NULL,
            captured_ms INTEGER NOT NULL,
            api_updated_at TEXT,
            soc REAL NOT NULL,
            odometer REAL NOT NULL,
            stock_range REAL,
            online INTEGER NOT NULL,
            ready INTEGER NOT NULL,
            charging INTEGER NOT NULL,
            sensors_json TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX idx_samples_time ON samples(captured_ms)")
        db.execSQL("CREATE INDEX idx_samples_odo ON samples(odometer)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized fun insert(t: TelemetrySnapshot, charging: Boolean? = null) {
        // A missing/invalid sensor value is unknown, not evidence that the cable was
        // unplugged. Carry forward the last confirmed state until EVACONNECT reports
        // an explicit true or false value.
        val resolvedCharging = charging ?: latestChargingState() ?: false
        val rawSensors = t.rawSensorsJson ?: org.json.JSONObject(t.sensors).toString()
        val previous = latestStoredSample()
        val now = System.currentTimeMillis()

        // EVACONNECT may return the same vehicle-side snapshot on every 15-second
        // poll. Do not persist it again when its source timestamp is unchanged.
        // If the API omits that timestamp, retain at most one unchanged heartbeat
        // per minute so continuity/gap detection still has real time anchors.
        if (previous != null && previous.matches(t, resolvedCharging, rawSensors)) {
            val repeatedSourceTimestamp = !t.updatedAt.isNullOrBlank() &&
                t.updatedAt == previous.apiUpdatedAt
            val withinHeartbeatWindow = now - previous.capturedAtMs < UNCHANGED_HEARTBEAT_INTERVAL_MS
            if (repeatedSourceTimestamp || (t.updatedAt.isNullOrBlank() && withinHeartbeatWindow)) {
                return
            }
        }

        val values = ContentValues().apply {
            put("captured_at", Instant.ofEpochMilli(now).toString())
            put("captured_ms", now)
            put("api_updated_at", t.updatedAt)
            put("soc", t.soc); put("odometer", t.odometer); put("stock_range", t.stockRange)
            put("online", if (t.online) 1 else 0); put("ready", t.ready?.let { if (it) 1 else 0 } ?: -1)
            put("charging", if (resolvedCharging) 1 else 0)
            put("sensors_json", rawSensors)
        }
        writableDatabase.insertOrThrow("samples", null, values)
    }

    private data class StoredSample(
        val capturedAtMs: Long,
        val apiUpdatedAt: String?,
        val soc: Double,
        val odometer: Double,
        val stockRange: Double?,
        val online: Boolean,
        val ready: Int,
        val charging: Boolean,
        val sensorsJson: String
    ) {
        fun matches(snapshot: TelemetrySnapshot, resolvedCharging: Boolean, rawSensors: String): Boolean =
            soc == snapshot.soc &&
                odometer == snapshot.odometer &&
                stockRange == snapshot.stockRange &&
                online == snapshot.online &&
                ready == (snapshot.ready?.let { if (it) 1 else 0 } ?: -1) &&
                charging == resolvedCharging &&
                canonicalJson(sensorsJson) == canonicalJson(rawSensors)
    }

    private fun latestStoredSample(): StoredSample? = readableDatabase.rawQuery(
        """SELECT captured_ms,api_updated_at,soc,odometer,stock_range,online,ready,charging,sensors_json
           FROM samples ORDER BY id DESC LIMIT 1""", null
    ).use { c ->
        if (!c.moveToFirst()) return@use null
        StoredSample(
            capturedAtMs = c.getLong(0),
            apiUpdatedAt = if (c.isNull(1)) null else c.getString(1),
            soc = c.getDouble(2),
            odometer = c.getDouble(3),
            stockRange = if (c.isNull(4)) null else c.getDouble(4),
            online = c.getInt(5) == 1,
            ready = c.getInt(6),
            charging = c.getInt(7) == 1,
            sensorsJson = c.getString(8)
        )
    }

    private fun canonicalJson(raw: String): String = runCatching {
        fun canonical(value: Any?): Any? = when (value) {
            is org.json.JSONObject -> org.json.JSONObject().also { out ->
                value.keys().asSequence().toList().sorted().forEach { key -> out.put(key, canonical(value.opt(key))) }
            }
            is org.json.JSONArray -> org.json.JSONArray().also { out ->
                for (index in 0 until value.length()) out.put(canonical(value.opt(index)))
            }
            else -> value
        }
        canonical(org.json.JSONObject(raw)).toString()
    }.getOrDefault(raw)

    internal fun batteryTemperatureFromRawJson(rawJson: String): Double? =
        findBatteryTemperature(rawJson)

    private companion object {
        const val UNCHANGED_HEARTBEAT_INTERVAL_MS = 60_000L
    }

    private fun latestChargingState(): Boolean? =
        readableDatabase.rawQuery(
            "SELECT charging FROM samples ORDER BY id DESC LIMIT 1", null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) == 1 else null
        }

    fun isChargingNow(nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = 90_000L): Boolean =
        readableDatabase.rawQuery(
            "SELECT charging,online,captured_ms FROM samples ORDER BY captured_ms DESC,id DESC LIMIT 1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use false
            val capturedAt = cursor.getLong(2)
            cursor.getInt(0) == 1 && cursor.getInt(1) == 1 &&
                nowMs - capturedAt in 0..maxAgeMs
        }

    /** Chronological SOC samples for the interactive battery graph. Only measured online values are plotted. */
    fun recentSocSamples(sinceMs: Long, limit: Int = 1500): List<SocSample> =
        readableDatabase.rawQuery(
            """SELECT captured_ms,soc,odometer,online,ready,charging,sensors_json
               FROM samples
               WHERE captured_ms >= ? AND online=1 AND soc BETWEEN 0 AND 100
               ORDER BY captured_ms ASC, id ASC""",
            arrayOf(sinceMs.toString())
        ).use { c ->
            val total = c.count
            val pointCount = minOf(total, limit.coerceAtLeast(2))
            val targetIndices = if (pointCount == total) {
                null
            } else {
                (0 until pointCount).map { point ->
                    (point.toLong() * (total - 1L) / (pointCount - 1L)).toInt()
                }.toHashSet()
            }
            val rows = ArrayList<SocSample>(pointCount)
            var index = 0
            var previousCapturedMs: Long? = null
            var gapSincePreviousPlotted = false
            while (c.moveToNext()) {
                val capturedMs = c.getLong(0)
                if (previousCapturedMs != null && capturedMs - previousCapturedMs > 90_000L) {
                    gapSincePreviousPlotted = true
                }
                if (targetIndices == null || index in targetIndices) {
                    val temp = findBatteryTemperature(c.getString(6))
                    rows.add(SocSample(
                        capturedAtMs = capturedMs,
                        soc = c.getDouble(1),
                        odometer = c.getDouble(2),
                        online = c.getInt(3) == 1,
                        ready = c.getInt(4).let { if (it < 0) null else it == 1 },
                        charging = c.getInt(5) == 1,
                        batteryTemp = temp,
                        gapBefore = gapSincePreviousPlotted
                    ))
                    gapSincePreviousPlotted = false
                }
                previousCapturedMs = capturedMs
                index++
            }
            rows
        }

    private fun findBooleanSensor(root: org.json.JSONObject, expectedName: String): Boolean? = runCatching {
        val sensors = root.optJSONObject("sensors") ?: root
        val expected = expectedName.lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit)
        val values = mutableListOf<Boolean>()
        val keys = sensors.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit) == expected) {
                val value = sensors.opt(key)
                val parsed = when (value) {
                    is Boolean -> value
                    is Number -> when (value.toInt()) { 1 -> true; 0 -> false; else -> null }
                    else -> when (value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT)) {
                        "true", "1", "yes", "да" -> true
                        "false", "0", "no", "нет" -> false
                        else -> null
                    }
                } ?: return@runCatching null
                values += parsed
            }
        }
        values.distinct().singleOrNull()
    }.getOrNull()

    private fun findVehicleSpeed(root: org.json.JSONObject): Double? {
        val names = setOf("speed")
        fun search(value: Any?): Double? = when (value) {
            is org.json.JSONObject -> {
                names.firstNotNullOfOrNull { name ->
                    value.opt(name)?.toString()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..250.0 }
                } ?: value.keys().asSequence().mapNotNull { key -> search(value.opt(key)) }.firstOrNull()
            }
            is org.json.JSONArray -> (0 until value.length()).asSequence().mapNotNull { index -> search(value.opt(index)) }.firstOrNull()
            else -> null
        }
        return search(root)
    }

    private fun findBatteryTemperature(rawJson: String): Double? {
        val names = listOf("batteryTemp", "batteryTemperature", "tractionBatteryTemp")
        fun search(value: Any?): Double? = when (value) {
            is org.json.JSONObject -> {
                names.firstNotNullOfOrNull { name ->
                    value.optString(name).toDoubleOrNull()?.takeIf { it.isFinite() }
                } ?: value.keys().asSequence()
                    .mapNotNull { key -> search(value.opt(key)) }
                    .firstOrNull()
            }
            is org.json.JSONArray -> (0 until value.length())
                .asSequence()
                .mapNotNull { index -> search(value.opt(index)) }
                .firstOrNull()
            else -> null
        }
        return runCatching { search(org.json.JSONObject(rawJson)) }.getOrNull()
    }

    /**
     * Chronological battery history, evenly sampled from the selected period.
     * Raw sensor JSON is parsed only for a bounded set of representative rows.
     */
    fun batteryHistory(capturedAfterMs: Long? = null, limit: Int = 4_000): List<BatteryHistorySample> {
        val cap = limit.coerceAtLeast(2)
        val where = if (capturedAfterMs == null) " WHERE online=1" else " WHERE captured_ms >= ? AND online=1"
        val args = capturedAfterMs?.let { arrayOf(it.toString()) }
        return readableDatabase.rawQuery(
            "SELECT captured_at,soc,odometer,sensors_json FROM samples$where ORDER BY captured_ms ASC,id ASC",
            args
        ).use { cursor ->
            val total = cursor.count
            val pointCount = minOf(total, cap)
            val targetIndices = if (pointCount < total && pointCount > 1) {
                (0 until pointCount).map { point ->
                    (point.toLong() * (total - 1).toLong() / (pointCount - 1).toLong()).toInt()
                }.toHashSet()
            } else {
                null
            }
            buildList {
                var index = 0
                while (cursor.moveToNext()) {
                    if (targetIndices == null || index in targetIndices) {
                        add(
                            BatteryHistorySample(
                                capturedAt = cursor.getString(0),
                                soc = cursor.getDouble(1),
                                odometer = cursor.getDouble(2),
                                sensorsJson = cursor.getString(3)
                            )
                        )
                    }
                    index++
                }
            }
        }
    }

    /** Temperature from the newest raw EVACONNECT snapshot; null when that snapshot has no measured value. */
    fun latestBatteryTemperature(): Double? = readableDatabase.rawQuery(
        "SELECT sensors_json FROM samples ORDER BY captured_ms DESC, id DESC LIMIT 1", null
    ).use { cursor ->
        if (cursor.moveToFirst()) findBatteryTemperature(cursor.getString(0)) else null
    }

    /** Outdoor air temperature only; cabin and climate setpoint sensors are deliberately excluded. */
    fun latestOutsideTemperature(): Double? = readableDatabase.rawQuery(
        "SELECT sensors_json FROM samples ORDER BY captured_ms DESC, id DESC LIMIT 1", null
    ).use { cursor ->
        if (cursor.moveToFirst()) findOutsideTemperature(cursor.getString(0)) else null
    }

    private fun findOutsideTemperature(rawJson: String): Double? =
        OutsideTemperatureParser.parse(rawJson)

    /** Wall-clock capture time of the newest locally persisted telemetry sample. */
    fun latestCapturedAtMs(): Long? = readableDatabase.rawQuery(
        "SELECT captured_ms FROM samples ORDER BY id DESC LIMIT 1", null
    ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getLong(0) else null
    }

    /** Capture timestamps for collection-gap diagnostics; includes online and offline API snapshots. */
    fun captureTimesSince(sinceMs: Long): List<Long> =
        readableDatabase.rawQuery(
            "SELECT captured_ms FROM samples WHERE captured_ms >= ? ORDER BY captured_ms ASC",
            arrayOf(sinceMs.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0))
            }
        }


    /** Daily distance reconstructed from odometer deltas and EVACONNECT vehicle timestamps. */
    fun dailyMileageKm(limit: Int = 20_000): Double? =
        readableDatabase.rawQuery(
            """SELECT captured_ms,api_updated_at,odometer,online,charging
               FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?""",
            arrayOf(limit.coerceIn(2, 20_000).toString())
        ).use { cursor ->
            val samples = buildList {
                while (cursor.moveToNext()) add(
                    DailyMileageCalculator.Sample(
                        capturedAtMs = cursor.getLong(0),
                        vehicleUpdatedAt = if (cursor.isNull(1)) null else cursor.getString(1),
                        odometerKm = cursor.getDouble(2),
                        online = cursor.getInt(3) == 1,
                        charging = cursor.getInt(4) == 1
                    )
                )
            }.asReversed()
            DailyMileageCalculator.distanceTodayKm(samples)
        }

    /** Raw locally captured points for conservative odometer-based trip reconstruction. */
    fun tripHistorySamples(limit: Int = 20_000): List<TripHistorySample> =
        readableDatabase.rawQuery(
            "SELECT id,captured_ms,odometer,soc,online,ready,charging,stock_range,sensors_json,api_updated_at FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(readTripHistorySample(cursor))
            }.asReversed()
        }

    /** Newly inserted trip samples after the last processed SQLite row ID. */
    fun tripHistorySamplesAfterId(afterId: Long): List<TripHistorySample> =
        readableDatabase.rawQuery(
            "SELECT id,captured_ms,odometer,soc,online,ready,charging,stock_range,sensors_json,api_updated_at FROM samples WHERE id > ? ORDER BY captured_ms ASC, id ASC",
            arrayOf(afterId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(readTripHistorySample(cursor))
            }
        }

    private fun readTripHistorySample(cursor: Cursor): TripHistorySample {
        val rawSensors = cursor.getString(8)
        val sensors = runCatching { org.json.JSONObject(rawSensors) }.getOrNull()
        return TripHistorySample(
            capturedAtMs = cursor.getLong(1),
            odometerKm = cursor.getDouble(2),
            socPercent = cursor.getDouble(3),
            online = cursor.getInt(4) == 1,
            charging = cursor.getInt(6) == 1,
            stockRangeKm = if (cursor.isNull(7)) null else cursor.getDouble(7),
            speedKmh = sensors?.let(::findVehicleSpeed),
            ignitionOn = sensors?.let { findBooleanSensor(it, "isIgnitionOn") },
            parked = sensors?.let { findBooleanSensor(it, "isParkedOn") },
            sampleId = cursor.getLong(0),
            apiUpdatedAt = if (cursor.isNull(9)) null else cursor.getString(9),
            rawSensorsJson = rawSensors,
            ready = cursor.getInt(5).let { if (it < 0) null else it == 1 }
        )
    }

    /** Full local snapshots for trip-level battery comparisons; raw sensor JSON is preserved. */
    fun tripBatterySamples(limit: Int = 20_000): List<TripBatterySample> =
        readableDatabase.rawQuery(
            "SELECT captured_ms,soc,online,charging,sensors_json FROM samples ORDER BY captured_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(TripBatterySample(
                    capturedAtMs = cursor.getLong(0),
                    socPercent = cursor.getDouble(1),
                    online = cursor.getInt(2) == 1,
                    charging = cursor.getInt(3) == 1,
                    sensorsJson = cursor.getString(4)
                ))
            }.asReversed()
        }
    /** Vehicle state samples: movement is verified from consecutive online odometer readings. */
    fun vehicleMovementSamples(limit: Int = 20_000): List<VehicleMovementState.Sample> =
        readableDatabase.rawQuery(
            "SELECT captured_ms,online,ready,odometer,charging FROM samples ORDER BY captured_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(VehicleMovementState.Sample(
                    capturedAtMs = cursor.getLong(0),
                    online = cursor.getInt(1) == 1,
                    ready = cursor.getInt(2).let { if (it < 0) null else it == 1 },
                    odometerKm = cursor.getDouble(3),
                    charging = cursor.getInt(4) == 1
                ))
            }
        }

    fun count(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM samples", null).use {
        it.moveToFirst(); it.getLong(0)
    }

    fun latest(): TelemetrySnapshot? = readableDatabase.rawQuery(
        "SELECT soc,odometer,stock_range,online,ready,api_updated_at,sensors_json FROM samples ORDER BY id DESC LIMIT 1", null
    ).use { c ->
        if (!c.moveToFirst()) return null
        val fullResponse = org.json.JSONObject(c.getString(6))
        val sensorsObj = fullResponse.optJSONObject("sensors") ?: fullResponse
        val sensors = sensorsObj.keys().asSequence().associateWith { key ->
            val value = sensorsObj.opt(key)
            if (value is org.json.JSONObject || value is org.json.JSONArray) value.toString() else value?.toString().orEmpty()
        }
        TelemetrySnapshot(c.getDouble(0), c.getDouble(1), if (c.isNull(2)) null else c.getDouble(2),
            c.getInt(3) == 1, c.getInt(4).let { if (it < 0) null else it == 1 }, if (c.isNull(5)) null else c.getString(5), sensors)
    }

    /** Latest insertion ID; used as a cheap cursor for incremental range-history reads. */
    fun latestSampleId(): Long? = readableDatabase.rawQuery(
        "SELECT id FROM samples ORDER BY id DESC LIMIT 1", null
    ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getLong(0) else null
    }

    /** Range samples inserted after the last processed SQLite row ID. */
    fun recentSamplesAfterId(afterId: Long): List<RangeEstimator.Sample> =
        readableDatabase.rawQuery(
            "SELECT odometer,soc,captured_ms,charging,online,api_updated_at FROM samples WHERE id > ? ORDER BY id ASC",
            arrayOf(afterId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    RangeEstimator.Sample(
                        odometerKm = cursor.getDouble(0),
                        socPercent = cursor.getDouble(1),
                        capturedAtMillis = cursor.getLong(2),
                        charging = cursor.getInt(3) == 1,
                        online = cursor.getInt(4) == 1,
                        apiUpdatedAt = if (cursor.isNull(5)) null else cursor.getString(5)
                    )
                )
            }
        }

    /** Full chronological history for range estimation, including offline rows as continuity markers. */
    fun recentSamples(limit: Int = 20_000): List<RangeEstimator.Sample> =
        readableDatabase.rawQuery(
            "SELECT odometer,soc,captured_ms,charging,online,api_updated_at FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?",
            arrayOf(limit.coerceIn(2, 20_000).toString())
        ).use { c ->
            val result = ArrayList<RangeEstimator.Sample>()
            while (c.moveToNext()) result.add(
                RangeEstimator.Sample(c.getDouble(0), c.getDouble(1), c.getLong(2),
                    c.getInt(3) == 1, c.getInt(4) == 1,
                    if (c.isNull(5)) null else c.getString(5))
            )
            result.reverse()
            result
        }

    companion object {
        @Volatile private var instance: SnapshotDb? = null
        fun get(context: Context): SnapshotDb = instance ?: synchronized(this) {
            instance ?: SnapshotDb(context).also { instance = it }
        }

        internal fun resetForTests() = synchronized(this) {
            instance?.close()
            instance = null
        }
    }
}
