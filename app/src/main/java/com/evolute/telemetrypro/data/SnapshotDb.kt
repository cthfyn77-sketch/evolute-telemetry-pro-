package com.evolute.telemetrypro.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.evolute.core.contracts.*
import com.evolute.core.data.ObservationRepository
import java.time.Instant

class SnapshotDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "evolute_telemetry_pro.sqlite", null, 2), ObservationRepository {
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
        createRawObservationsTable(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createRawObservationsTable(db)
    }

    private fun createRawObservationsTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS raw_observations(
            observation_id TEXT PRIMARY KEY NOT NULL,
            source_id TEXT NOT NULL,
            schema_version TEXT NOT NULL,
            measured_at_utc TEXT,
            captured_at_utc TEXT NOT NULL,
            stored_at_utc TEXT NOT NULL,
            values_json TEXT NOT NULL,
            payload_digest TEXT NOT NULL,
            payload_json TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_raw_observations_source_time ON raw_observations(source_id, captured_at_utc)")
    }

    override fun append(observation: RawObservation): CoreResult<RawObservation> = synchronized(this) {
        val db = writableDatabase
        val existingDigest = db.rawQuery(
            "SELECT payload_digest FROM raw_observations WHERE observation_id=?",
            arrayOf(observation.observationId)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        if (existingDigest != null) {
            return@synchronized if (existingDigest == observation.payloadDigest) {
                CoreResult.Success(observation)
            } else {
                CoreResult.Rejected(CoreError(CoreErrorCode.INTEGRITY_ERROR, "RAW_ID_DIGEST_CONFLICT"))
            }
        }
        if (observation.observationId.isBlank() || observation.sourceId.isBlank() ||
            observation.payloadDigest.isBlank()
        ) return@synchronized CoreResult.Rejected(
            CoreError(CoreErrorCode.VALIDATION_ERROR, "RAW_OBSERVATION_INVALID")
        )
        val values = ContentValues().apply {
            put("observation_id", observation.observationId)
            put("source_id", observation.sourceId)
            put("schema_version", observation.schemaVersion)
            if (observation.measuredAtUtc == null) putNull("measured_at_utc")
            else put("measured_at_utc", observation.measuredAtUtc.toString())
            put("captured_at_utc", observation.capturedAtUtc.toString())
            put("stored_at_utc", observation.storedAtUtc.toString())
            put("values_json", org.json.JSONObject(observation.values).toString())
            put("payload_digest", observation.payloadDigest)
            put("payload_json", observation.payloadJson)
        }
        val persisted = observation.copy(values = observation.values.toMap(), storedAtUtc = Instant.now())
        values.put("stored_at_utc", persisted.storedAtUtc.toString())
        db.insertOrThrow("raw_observations", null, values)
        CoreResult.Success(persisted)
    }

    override fun find(observationId: String): RawObservation? =
        readableDatabase.rawQuery(
            "SELECT observation_id,source_id,schema_version,measured_at_utc,captured_at_utc,stored_at_utc,values_json,payload_digest,payload_json FROM raw_observations WHERE observation_id=?",
            arrayOf(observationId)
        ).use { cursor -> if (cursor.moveToFirst()) readRawObservation(cursor) else null }

    override fun latest(sourceId: String): RawObservation? =
        readableDatabase.rawQuery(
            "SELECT observation_id,source_id,schema_version,measured_at_utc,captured_at_utc,stored_at_utc,values_json,payload_digest,payload_json FROM raw_observations WHERE source_id=? ORDER BY captured_at_utc DESC,rowid DESC LIMIT 1",
            arrayOf(sourceId)
        ).use { cursor -> if (cursor.moveToFirst()) readRawObservation(cursor) else null }

    private fun readRawObservation(cursor: android.database.Cursor): RawObservation {
        val valuesObject = org.json.JSONObject(cursor.getString(6))
        val values = valuesObject.keys().asSequence().associateWith { valuesObject.optString(it) }
        return RawObservation(
            observationId = cursor.getString(0),
            sourceId = cursor.getString(1),
            schemaVersion = cursor.getString(2),
            measuredAtUtc = if (cursor.isNull(3)) null else Instant.parse(cursor.getString(3)),
            capturedAtUtc = Instant.parse(cursor.getString(4)),
            storedAtUtc = Instant.parse(cursor.getString(5)),
            values = values,
            payloadDigest = cursor.getString(7),
            payloadJson = cursor.getString(8)
        )
    }

    @Synchronized fun insert(t: TelemetrySnapshot, charging: Boolean? = null) {
        // A missing/invalid sensor value is unknown, not evidence that the cable was
        // unplugged. Carry forward the last confirmed state until EvaAssist reports
        // an explicit true or false value.
        val resolvedCharging = charging ?: latestChargingState() ?: false
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("captured_at", Instant.ofEpochMilli(now).toString())
            put("captured_ms", now)
            put("api_updated_at", t.updatedAt)
            put("soc", t.soc); put("odometer", t.odometer); put("stock_range", t.stockRange)
            put("online", if (t.online) 1 else 0); put("ready", t.ready?.let { if (it) 1 else 0 } ?: -1)
            put("charging", if (resolvedCharging) 1 else 0)
            put("sensors_json", t.rawSensorsJson ?: org.json.JSONObject(t.sensors).toString())
        }
        writableDatabase.insertOrThrow("samples", null, values)
    }

    private fun latestChargingState(): Boolean? =
        readableDatabase.rawQuery(
            "SELECT charging FROM samples ORDER BY id DESC LIMIT 1", null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) == 1 else null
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

    private fun findBooleanSensor(rawJson: String, expectedName: String): Boolean? = runCatching {
        val root = org.json.JSONObject(rawJson)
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

    private fun findVehicleSpeed(rawJson: String): Double? {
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
        return runCatching { search(org.json.JSONObject(rawJson)) }.getOrNull()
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

    /** Temperature from the newest raw EvaAssist snapshot; null when that snapshot has no measured value. */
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


    /** Daily distance reconstructed from odometer deltas and EvaAssist vehicle timestamps. */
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
            "SELECT captured_ms,odometer,soc,online,charging,stock_range,sensors_json,ready FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    cursor.getString(6).let { rawSensors ->
                        TripHistorySample(
                            capturedAtMs = cursor.getLong(0),
                            odometerKm = cursor.getDouble(1),
                            socPercent = cursor.getDouble(2),
                            online = cursor.getInt(3) == 1,
                            charging = cursor.getInt(4) == 1,
                            stockRangeKm = if (cursor.isNull(5)) null else cursor.getDouble(5),
                            speedKmh = findVehicleSpeed(rawSensors),
                            ignitionOn = findBooleanSensor(rawSensors, "isIgnitionOn"),
                            parked = findBooleanSensor(rawSensors, "isParkedOn"),
                            ready = cursor.getInt(7).let { if (it < 0) null else it == 1 }
                        )
                    }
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
