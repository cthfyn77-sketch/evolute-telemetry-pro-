package com.evolute.telemetrypro.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant
import java.time.OffsetDateTime
import java.time.LocalDateTime
import java.time.ZoneOffset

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

    @Synchronized fun insert(t: TelemetrySnapshot, charging: Boolean = false) {
        // Use the vehicle/API event timestamp for every history and estimator calculation.
        // Receipt time is only a fallback when EVACONNECT omits or malforms updated_at.
        val capturedMs = parseTelemetryTimestampMillis(t.updatedAt) ?: System.currentTimeMillis()
        val values = ContentValues().apply {
            put("captured_at", Instant.ofEpochMilli(capturedMs).toString())
            put("captured_ms", capturedMs)
            put("api_updated_at", t.updatedAt)
            put("soc", t.soc); put("odometer", t.odometer); put("stock_range", t.stockRange)
            put("online", if (t.online) 1 else 0); put("ready", t.ready?.let { if (it) 1 else 0 } ?: -1)
            put("charging", if (charging) 1 else 0)
            put("sensors_json", t.rawSensorsJson ?: org.json.JSONObject(t.sensors).toString())
        }
        writableDatabase.insertOrThrow("samples", null, values)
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

    /** Chronological battery history for the selected period; raw sensor JSON is read unchanged. */
    fun batteryHistory(capturedAfterMs: Long? = null): List<BatteryHistorySample> {
        val sql = if (capturedAfterMs == null) {
            "SELECT captured_at,soc,odometer,sensors_json FROM samples ORDER BY captured_ms ASC"
        } else {
            "SELECT captured_at,soc,odometer,sensors_json FROM samples WHERE captured_ms >= ? ORDER BY captured_ms ASC"
        }
        val args = capturedAfterMs?.let { arrayOf(it.toString()) }
        return readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    BatteryHistorySample(
                        capturedAt = cursor.getString(0),
                        soc = cursor.getDouble(1),
                        odometer = cursor.getDouble(2),
                        sensorsJson = cursor.getString(3)
                    )
                )
            }
        }
    }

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


    /** Raw locally captured points for conservative odometer-based trip reconstruction. */
    fun tripHistorySamples(limit: Int = 20_000): List<TripHistorySample> =
        readableDatabase.rawQuery(
            "SELECT captured_ms,odometer,soc,online,charging FROM samples ORDER BY captured_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    TripHistorySample(
                        capturedAtMs = cursor.getLong(0),
                        odometerKm = cursor.getDouble(1),
                        socPercent = cursor.getDouble(2),
                        online = cursor.getInt(3) == 1,
                        charging = cursor.getInt(4) == 1
                    )
                )
            }.asReversed()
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
    /** Vehicle state samples: only online and API ready flag are used. */
    fun vehicleMovementSamples(limit: Int = 20_000): List<VehicleMovementState.Sample> =
        readableDatabase.rawQuery(
            "SELECT captured_ms,online,ready FROM samples ORDER BY captured_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(VehicleMovementState.Sample(
                    capturedAtMs = cursor.getLong(0),
                    online = cursor.getInt(1) == 1,
                    ready = cursor.getInt(2).let { if (it < 0) null else it == 1 }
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

    /**
     * Full input history needed to reconstruct the rolling 20-km range estimate
     * after process restart. Keep every online sample in the latest 20 km,
     * including repeated odometer values while parked, plus all samples at the
     * nearest preceding odometer value as the starting anchor.
     *
     * Do not cap by row count: dense telemetry can easily exceed 500 records
     * inside the estimator's distance window.
     */
    fun recentSamples(): List<RangeEstimator.Sample> {
        val latestOdometer = readableDatabase.rawQuery(
            "SELECT odometer FROM samples WHERE online = 1 ORDER BY captured_ms DESC, id DESC LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getDouble(0) else return emptyList()
        }
        val cutoff = latestOdometer - 20.0
        return readableDatabase.rawQuery(
            """SELECT odometer,soc,captured_ms,charging
               FROM samples
               WHERE online = 1 AND (
                   odometer >= ? OR
                   odometer = (
                       SELECT MAX(odometer) FROM samples
                       WHERE online = 1 AND odometer < ?
                   )
               )
               ORDER BY captured_ms ASC, id ASC""",
            arrayOf(cutoff.toString(), cutoff.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    RangeEstimator.Sample(
                        cursor.getDouble(0),
                        cursor.getDouble(1),
                        cursor.getLong(2),
                        cursor.getInt(3) == 1
                    )
                )
            }
        }
    }

    companion object {
        /** Parse EVACONNECT ISO-8601 timestamps without consulting the phone timezone. */
        internal fun parseTelemetryTimestampMillis(value: String?): Long? {
            val timestamp = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            timestamp.toLongOrNull()?.let { raw ->
                return when (timestamp.length) {
                    10 -> raw * 1000L // Unix seconds
                    13 -> raw         // Unix milliseconds
                    else -> null
                }
            }
            return runCatching { Instant.parse(timestamp).toEpochMilli() }
                .recoverCatching { OffsetDateTime.parse(timestamp).toInstant().toEpochMilli() }
                // Offset-free vehicle wall time is kept on a neutral UTC timeline;
                // this preserves elapsed intervals without using the phone timezone.
                .recoverCatching { LocalDateTime.parse(timestamp).toInstant(ZoneOffset.UTC).toEpochMilli() }
                .getOrNull()
        }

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
