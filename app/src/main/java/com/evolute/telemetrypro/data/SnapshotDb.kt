package com.evolute.telemetrypro.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.evolute.core.contracts.*
import com.evolute.core.data.ObservationRepository
import com.evolute.core.trips.charging.TripChargingRepository
import com.evolute.core.operations.OperationRepository
import com.evolute.core.observability.AuditTrail
import com.evolute.core.configuration.ConfigurationRepository
import java.time.Instant

class SnapshotDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "evolute_telemetry_pro.sqlite", null, SCHEMA_VERSION), ObservationRepository, TripChargingRepository, OperationRepository, AuditTrail, ConfigurationRepository {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE samples(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            observation_id TEXT,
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
        db.execSQL("CREATE UNIQUE INDEX idx_samples_observation_id ON samples(observation_id) WHERE observation_id IS NOT NULL")
        db.execSQL("CREATE INDEX idx_samples_odo ON samples(odometer)")
        createRawObservationsTable(db)
        ensureRawCaptureTimeColumn(db)
        createTripChargingTables(db)
        createOperationTable(db)
        createAuditTable(db)
        createConfigurationTable(db)
        createQualityAssessmentTable(db)
        createUpdateInstallStateTable(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createRawObservationsTable(db)
        if (oldVersion < 3) createTripChargingTables(db)
        if (oldVersion < 4) createOperationTable(db)
        if (oldVersion < 5) createAuditTable(db)
        if (oldVersion < 6) createConfigurationTable(db)
        if (oldVersion < 7) migrateNullableTripOdometer(db)
        if (oldVersion < 8) addSampleObservationIdentity(db)
        if (oldVersion < 9) {
            // Older/test databases may have an incomplete v6 table set; ensure the
            // operation snapshot table exists before backfilling its transition baseline.
            createOperationTable(db)
            createOperationTransitionTable(db)
            db.execSQL("""
                INSERT OR IGNORE INTO operation_transitions(
                    operation_id,state_version,state,changed_at_utc,result_code,restrictions_json
                )
                SELECT operation_id,state_version,state,updated_at_utc,result_code,restrictions_json
                FROM operation_records
            """)
        }
        if (oldVersion < 10) {
            createTripChargingTables(db)
            addChargingTemperatureEvidence(db)
        }
        if (oldVersion < 11) createQualityAssessmentTable(db)
        if (oldVersion < 12) {
            createRawObservationsTable(db)
            ensureRawCaptureTimeColumn(db)
        }
        if (oldVersion < 13) createUpdateInstallStateTable(db)
    }


    private fun addSampleObservationIdentity(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE samples ADD COLUMN observation_id TEXT")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_samples_observation_id ON samples(observation_id) WHERE observation_id IS NOT NULL")
    }

    /**
     * Only the newest captured EvaAssist observation may advance live trip/charging state.
     * Older observations remain in raw/history storage but cannot rewind runtime state.
     */
    @Synchronized
    fun isLatestRawObservation(observationId: String): Boolean {
        val db = readableDatabase
        val sourceId = db.rawQuery(
            "SELECT source_id FROM raw_observations WHERE observation_id=?",
            arrayOf(observationId)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: return false

        // Parse Instant values instead of sorting ISO text or millisecond epochs:
        // both lose ordering when timestamps have variable fractional precision.
        val latest = db.rawQuery(
            "SELECT observation_id,captured_at_utc FROM raw_observations WHERE source_id=?",
            arrayOf(sourceId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val capturedAt = runCatching { Instant.parse(cursor.getString(1)) }
                        .getOrDefault(Instant.MIN)
                    add(cursor.getString(0) to capturedAt)
                }
            }.maxWithOrNull(compareBy<Pair<String, Instant>> { it.second }.thenBy { it.first })
        }
        return latest?.first == observationId
    }

    private fun ensureRawCaptureTimeColumn(db: SQLiteDatabase) {
        val hasCaptureMillis = db.rawQuery("PRAGMA table_info(raw_observations)", null).use { cursor ->
            val nameColumn = cursor.getColumnIndex("name")
            var found = false
            while (cursor.moveToNext()) {
                if (nameColumn >= 0 && cursor.getString(nameColumn) == "captured_at_ms") found = true
            }
            found
        }
        if (!hasCaptureMillis) {
            db.execSQL("ALTER TABLE raw_observations ADD COLUMN captured_at_ms INTEGER NOT NULL DEFAULT 0")
        }
        db.execSQL("""
            UPDATE raw_observations
            SET captured_at_ms = CAST((julianday(captured_at_utc) - 2440587.5) * 86400000 AS INTEGER)
            WHERE captured_at_ms = 0
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_raw_observations_source_capture_ms ON raw_observations(source_id, captured_at_ms, observation_id)")
    }

    private fun createRawObservationsTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS raw_observations(
            observation_id TEXT PRIMARY KEY NOT NULL,
            source_id TEXT NOT NULL,
            schema_version TEXT NOT NULL,
            measured_at_utc TEXT,
            captured_at_utc TEXT NOT NULL,
            captured_at_ms INTEGER NOT NULL,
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
            put("captured_at_ms", observation.capturedAtUtc.toEpochMilli())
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
            "SELECT observation_id,source_id,schema_version,measured_at_utc,captured_at_utc,stored_at_utc,values_json,payload_digest,payload_json FROM raw_observations WHERE source_id=?",
            arrayOf(sourceId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(readRawObservation(cursor))
            }.maxWithOrNull(compareBy<RawObservation> { it.capturedAtUtc }.thenBy { it.observationId })
        }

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

    @Synchronized fun insert(
        t: TelemetrySnapshot,
        charging: Boolean? = null,
        observationId: String? = null,
        capturedAtMs: Long? = null
    ) {
        // A missing/invalid sensor value is unknown, not evidence that the cable was
        // unplugged. Carry forward the last confirmed state until EvaAssist reports
        // an explicit true or false value.
        val resolvedCharging = charging ?: latestChargingState() ?: false
        val now = capturedAtMs ?: System.currentTimeMillis()
        val values = ContentValues().apply {
            if (observationId == null) putNull("observation_id") else put("observation_id", observationId)
            put("captured_at", Instant.ofEpochMilli(now).toString())
            put("captured_ms", now)
            put("api_updated_at", t.updatedAt)
            put("soc", t.soc); put("odometer", t.odometer); put("stock_range", t.stockRange)
            put("online", if (t.online) 1 else 0); put("ready", t.ready?.let { if (it) 1 else 0 } ?: -1)
            put("charging", if (resolvedCharging) 1 else 0)
            put("sensors_json", t.rawSensorsJson ?: org.json.JSONObject(t.sensors).toString())
        }
        if (observationId == null) {
            writableDatabase.insertOrThrow("samples", null, values)
        } else {
            writableDatabase.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    /**
     * Atomically insert a normalized sample once for its source observation.
     * The unique observation index is the final guard against concurrent duplicate ingestion.
     */
    @Synchronized
    fun insertIfAbsent(
        t: TelemetrySnapshot,
        charging: Boolean?,
        observationId: String,
        capturedAtMs: Long
    ): Boolean {
        require(observationId.isNotBlank())
        val resolvedCharging = charging ?: latestChargingState() ?: false
        val values = ContentValues().apply {
            put("observation_id", observationId)
            put("captured_at", Instant.ofEpochMilli(capturedAtMs).toString())
            put("captured_ms", capturedAtMs)
            put("api_updated_at", t.updatedAt)
            put("soc", t.soc)
            put("odometer", t.odometer)
            put("stock_range", t.stockRange)
            put("online", if (t.online) 1 else 0)
            put("ready", t.ready?.let { if (it) 1 else 0 } ?: -1)
            put("charging", if (resolvedCharging) 1 else 0)
            put("sensors_json", t.rawSensorsJson ?: org.json.JSONObject(t.sensors).toString())
        }
        return writableDatabase.insertWithOnConflict(
            "samples", null, values, SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    private fun latestChargingState(): Boolean? =
        readableDatabase.rawQuery(
            "SELECT charging FROM samples ORDER BY captured_ms DESC, id DESC LIMIT 1", null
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

    private fun findBatteryTemperature(rawJson: String): Double? =
        BatteryTemperatureParser.parseJson(rawJson)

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
        "SELECT captured_ms FROM samples ORDER BY captured_ms DESC, id DESC LIMIT 1", null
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
            "SELECT captured_ms,odometer,soc,online,charging,stock_range,sensors_json FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?",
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
                            parked = findBooleanSensor(rawSensors, "isParkedOn")
                        )
                    }
                )
            }.asReversed()
        }

    /** Full local snapshots for trip-level battery comparisons; raw sensor JSON is preserved. */
    fun tripBatterySamples(limit: Int = 20_000): List<TripBatterySample> =
        readableDatabase.rawQuery(
            "SELECT captured_ms,soc,online,charging,sensors_json FROM samples ORDER BY captured_ms DESC, id DESC LIMIT ?",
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
            "SELECT captured_ms,online,odometer,charging,sensors_json FROM samples ORDER BY captured_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(VehicleMovementState.Sample(
                    capturedAtMs = cursor.getLong(0),
                    online = cursor.getInt(1) == 1,
                    ignitionOn = findBooleanSensor(cursor.getString(4), "isIgnitionOn"),
                    parked = findBooleanSensor(cursor.getString(4), "isParkedOn")
                ))
            }
        }

    fun count(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM samples", null).use {
        it.moveToFirst(); it.getLong(0)
    }

    fun latest(): TelemetrySnapshot? = readableDatabase.rawQuery(
        "SELECT soc,odometer,stock_range,online,ready,api_updated_at,sensors_json FROM samples ORDER BY captured_ms DESC, id DESC LIMIT 1", null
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



    private fun migrateNullableTripOdometer(db: SQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS idx_trip_records_started")
        db.execSQL("ALTER TABLE trip_records RENAME TO trip_records_legacy")
        db.execSQL("""CREATE TABLE trip_records(
            trip_id TEXT PRIMARY KEY NOT NULL,
            started_at_utc TEXT NOT NULL,
            ended_at_utc TEXT,
            start_odometer_km REAL,
            end_odometer_km REAL,
            start_soc_percent REAL,
            end_soc_percent REAL,
            status TEXT NOT NULL
        )""")
        db.execSQL("""INSERT INTO trip_records(
            trip_id,started_at_utc,ended_at_utc,start_odometer_km,end_odometer_km,
            start_soc_percent,end_soc_percent,status
        ) SELECT trip_id,started_at_utc,ended_at_utc,start_odometer_km,end_odometer_km,
            start_soc_percent,end_soc_percent,status FROM trip_records_legacy""")
        db.execSQL("DROP TABLE trip_records_legacy")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_records_started ON trip_records(started_at_utc)")
    }

    private fun createTripChargingTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS trip_records(
            trip_id TEXT PRIMARY KEY NOT NULL,
            started_at_utc TEXT NOT NULL,
            ended_at_utc TEXT,
            start_odometer_km REAL,
            end_odometer_km REAL,
            start_soc_percent REAL,
            end_soc_percent REAL,
            status TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trip_records_started ON trip_records(started_at_utc)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS charging_sessions(
            session_id TEXT PRIMARY KEY NOT NULL,
            cable_connected_at_utc TEXT NOT NULL,
            cable_disconnected_at_utc TEXT,
            first_energy_at_utc TEXT,
            last_energy_at_utc TEXT,
            status TEXT NOT NULL,
            battery_temperature_before_c REAL,
            battery_temperature_after_c REAL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_charging_sessions_connected ON charging_sessions(cable_connected_at_utc)")
    }

    private fun addChargingTemperatureEvidence(db: SQLiteDatabase) {
        fun hasColumn(column: String): Boolean =
            db.rawQuery("PRAGMA table_info(charging_sessions)", null).use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0 && cursor.getString(nameIndex) == column) return@use true
                }
                false
            }
        if (!hasColumn("battery_temperature_before_c")) {
            db.execSQL("ALTER TABLE charging_sessions ADD COLUMN battery_temperature_before_c REAL")
        }
        if (!hasColumn("battery_temperature_after_c")) {
            db.execSQL("ALTER TABLE charging_sessions ADD COLUMN battery_temperature_after_c REAL")
        }
    }

    @Synchronized
    override fun loadActiveTrip(): TripRecord? =
        readableDatabase.rawQuery(
            "SELECT trip_id,started_at_utc,ended_at_utc,start_odometer_km,end_odometer_km,start_soc_percent,end_soc_percent,status FROM trip_records WHERE status='ACTIVE' AND ended_at_utc IS NULL ORDER BY started_at_utc DESC LIMIT 1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else TripRecord(
                tripId = cursor.getString(0),
                startedAtUtc = Instant.parse(cursor.getString(1)),
                endedAtUtc = if (cursor.isNull(2)) null else Instant.parse(cursor.getString(2)),
                startOdometerKm = if (cursor.isNull(3)) null else cursor.getDouble(3),
                endOdometerKm = if (cursor.isNull(4)) null else cursor.getDouble(4),
                startSocPercent = if (cursor.isNull(5)) null else cursor.getDouble(5),
                endSocPercent = if (cursor.isNull(6)) null else cursor.getDouble(6),
                status = cursor.getString(7)
            )
        }

    @Synchronized
    override fun saveTrip(record: TripRecord) {
        val values = ContentValues().apply {
            put("trip_id", record.tripId)
            put("started_at_utc", record.startedAtUtc.toString())
            if (record.endedAtUtc == null) putNull("ended_at_utc") else put("ended_at_utc", record.endedAtUtc.toString())
            if (record.startOdometerKm == null) putNull("start_odometer_km") else put("start_odometer_km", record.startOdometerKm)
            if (record.endOdometerKm == null) putNull("end_odometer_km") else put("end_odometer_km", record.endOdometerKm)
            if (record.startSocPercent == null) putNull("start_soc_percent") else put("start_soc_percent", record.startSocPercent)
            if (record.endSocPercent == null) putNull("end_soc_percent") else put("end_soc_percent", record.endSocPercent)
            put("status", record.status)
        }
        writableDatabase.insertWithOnConflict("trip_records", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun loadTrips(): List<TripRecord> =
        readableDatabase.rawQuery(
            "SELECT trip_id,started_at_utc,ended_at_utc,start_odometer_km,end_odometer_km,start_soc_percent,end_soc_percent,status FROM trip_records ORDER BY started_at_utc ASC",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(TripRecord(
                    tripId = cursor.getString(0),
                    startedAtUtc = Instant.parse(cursor.getString(1)),
                    endedAtUtc = if (cursor.isNull(2)) null else Instant.parse(cursor.getString(2)),
                    startOdometerKm = if (cursor.isNull(3)) null else cursor.getDouble(3),
                    endOdometerKm = if (cursor.isNull(4)) null else cursor.getDouble(4),
                    startSocPercent = if (cursor.isNull(5)) null else cursor.getDouble(5),
                    endSocPercent = if (cursor.isNull(6)) null else cursor.getDouble(6),
                    status = cursor.getString(7)
                ))
            }
        }

    @Synchronized
    override fun loadActiveChargingSession(): ChargingSessionRecord? =
        readableDatabase.rawQuery(
            "SELECT session_id,cable_connected_at_utc,cable_disconnected_at_utc,first_energy_at_utc,last_energy_at_utc,status,battery_temperature_before_c,battery_temperature_after_c FROM charging_sessions WHERE cable_disconnected_at_utc IS NULL AND status IN ('CONNECTED','ENERGY_ACTIVE') ORDER BY cable_connected_at_utc DESC LIMIT 1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else ChargingSessionRecord(
                sessionId = cursor.getString(0),
                cableConnectedAtUtc = Instant.parse(cursor.getString(1)),
                cableDisconnectedAtUtc = if (cursor.isNull(2)) null else Instant.parse(cursor.getString(2)),
                firstEnergyAtUtc = if (cursor.isNull(3)) null else Instant.parse(cursor.getString(3)),
                lastEnergyAtUtc = if (cursor.isNull(4)) null else Instant.parse(cursor.getString(4)),
                status = cursor.getString(5),
                batteryTemperatureBeforeC = if (cursor.isNull(6)) null else cursor.getDouble(6),
                batteryTemperatureAfterC = if (cursor.isNull(7)) null else cursor.getDouble(7)
            )
        }

    @Synchronized
    override fun saveChargingSession(record: ChargingSessionRecord) {
        val values = ContentValues().apply {
            put("session_id", record.sessionId)
            put("cable_connected_at_utc", record.cableConnectedAtUtc.toString())
            if (record.cableDisconnectedAtUtc == null) putNull("cable_disconnected_at_utc") else put("cable_disconnected_at_utc", record.cableDisconnectedAtUtc.toString())
            if (record.firstEnergyAtUtc == null) putNull("first_energy_at_utc") else put("first_energy_at_utc", record.firstEnergyAtUtc.toString())
            if (record.lastEnergyAtUtc == null) putNull("last_energy_at_utc") else put("last_energy_at_utc", record.lastEnergyAtUtc.toString())
            put("status", record.status)
            if (record.batteryTemperatureBeforeC == null) putNull("battery_temperature_before_c") else put("battery_temperature_before_c", record.batteryTemperatureBeforeC)
            if (record.batteryTemperatureAfterC == null) putNull("battery_temperature_after_c") else put("battery_temperature_after_c", record.batteryTemperatureAfterC)
        }
        writableDatabase.insertWithOnConflict("charging_sessions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun loadChargingSessions(): List<ChargingSessionRecord> =
        readableDatabase.rawQuery(
            "SELECT session_id,cable_connected_at_utc,cable_disconnected_at_utc,first_energy_at_utc,last_energy_at_utc,status,battery_temperature_before_c,battery_temperature_after_c FROM charging_sessions ORDER BY cable_connected_at_utc ASC",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ChargingSessionRecord(
                    sessionId = cursor.getString(0),
                    cableConnectedAtUtc = Instant.parse(cursor.getString(1)),
                    cableDisconnectedAtUtc = if (cursor.isNull(2)) null else Instant.parse(cursor.getString(2)),
                    firstEnergyAtUtc = if (cursor.isNull(3)) null else Instant.parse(cursor.getString(3)),
                    lastEnergyAtUtc = if (cursor.isNull(4)) null else Instant.parse(cursor.getString(4)),
                    status = cursor.getString(5),
                    batteryTemperatureBeforeC = if (cursor.isNull(6)) null else cursor.getDouble(6),
                    batteryTemperatureAfterC = if (cursor.isNull(7)) null else cursor.getDouble(7)
                ))
            }
        }


    private fun createOperationTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS operation_records(
            operation_id TEXT PRIMARY KEY NOT NULL,
            operation_type TEXT NOT NULL,
            definition_version TEXT NOT NULL,
            initiator_id TEXT NOT NULL,
            core_instance_id TEXT NOT NULL,
            input_digest TEXT NOT NULL,
            correlation_id TEXT,
            state TEXT NOT NULL,
            state_version INTEGER NOT NULL,
            created_at_utc TEXT NOT NULL,
            updated_at_utc TEXT NOT NULL,
            started_at_utc TEXT,
            completed_at_utc TEXT,
            result_code TEXT,
            restrictions_json TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_operation_records_updated ON operation_records(updated_at_utc)")
        createOperationTransitionTable(db)
    }

    private fun createOperationTransitionTable(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS operation_transitions(
                operation_id TEXT NOT NULL,
                state_version INTEGER NOT NULL,
                state TEXT NOT NULL,
                changed_at_utc TEXT NOT NULL,
                result_code TEXT,
                restrictions_json TEXT NOT NULL,
                PRIMARY KEY(operation_id,state_version)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_operation_transitions_operation ON operation_transitions(operation_id,state_version)")
        db.execSQL("""
            CREATE TRIGGER IF NOT EXISTS trg_operation_transitions_no_update
            BEFORE UPDATE ON operation_transitions BEGIN
                SELECT RAISE(ABORT, 'OPERATION_HISTORY_APPEND_ONLY');
            END
        """)
        db.execSQL("""
            CREATE TRIGGER IF NOT EXISTS trg_operation_transitions_no_delete
            BEFORE DELETE ON operation_transitions BEGIN
                SELECT RAISE(ABORT, 'OPERATION_HISTORY_APPEND_ONLY');
            END
        """)
    }

    @Synchronized
    override fun saveOperation(record: OperationRecord) {
        require(record.operationId.isNotBlank() && record.stateVersion >= 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT state_version,state FROM operation_records WHERE operation_id=?",
                arrayOf(record.operationId)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) to OperationState.valueOf(cursor.getString(1))
                else null
            }
            when {
                current == null && record.stateVersion != 0L ->
                    throw IllegalStateException("OPERATION_INITIAL_VERSION_INVALID")
                current != null && record.stateVersion < current.first ->
                    throw IllegalStateException("OPERATION_VERSION_ROLLBACK")
                current != null && record.stateVersion == current.first && record.state != current.second ->
                    throw IllegalStateException("OPERATION_VERSION_STATE_CONFLICT")
                current != null && record.stateVersion > current.first + 1L ->
                    throw IllegalStateException("OPERATION_VERSION_GAP")
            }

            val restrictions = org.json.JSONArray().apply {
                record.restrictions.sorted().forEach { put(it) }
            }
            val values = ContentValues().apply {
                put("operation_id", record.operationId)
                put("operation_type", record.operationType)
                put("definition_version", record.definitionVersion)
                put("initiator_id", record.initiatorId)
                put("core_instance_id", record.coreInstanceId)
                put("input_digest", record.inputDigest)
                if (record.correlationId == null) putNull("correlation_id") else put("correlation_id", record.correlationId)
                put("state", record.state.name)
                put("state_version", record.stateVersion)
                put("created_at_utc", record.createdAtUtc.toString())
                put("updated_at_utc", record.updatedAtUtc.toString())
                if (record.startedAtUtc == null) putNull("started_at_utc") else put("started_at_utc", record.startedAtUtc.toString())
                if (record.completedAtUtc == null) putNull("completed_at_utc") else put("completed_at_utc", record.completedAtUtc.toString())
                if (record.resultCode == null) putNull("result_code") else put("result_code", record.resultCode)
                put("restrictions_json", restrictions.toString())
            }
            db.insertWithOnConflict("operation_records", null, values, SQLiteDatabase.CONFLICT_REPLACE)

            if (current == null || record.stateVersion > current.first) {
                val transition = ContentValues().apply {
                    put("operation_id", record.operationId)
                    put("state_version", record.stateVersion)
                    put("state", record.state.name)
                    put("changed_at_utc", record.updatedAtUtc.toString())
                    if (record.resultCode == null) putNull("result_code") else put("result_code", record.resultCode)
                    put("restrictions_json", restrictions.toString())
                }
                db.insertOrThrow("operation_transitions", null, transition)
            }
            if (current == null || record.stateVersion > current.first) {
                appendOperationAuditInTransaction(db, record)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Operation state and its audit evidence share one SQLite transaction.
     * If the existing chain is corrupt or the audit insert fails, the operation
     * write is rolled back as well (fail closed).
     */
    private fun appendOperationAuditInTransaction(db: SQLiteDatabase, record: OperationRecord) {
        if (!verifyAuditIntegrity()) {
            throw IllegalStateException("AUDIT_CHAIN_INVALID")
        }
        val previous = db.rawQuery(
            "SELECT record_digest FROM audit_records ORDER BY sequence_id DESC LIMIT 1", null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "" }
        val audit = AuditRecord(
            auditId = java.util.UUID.randomUUID().toString(),
            operationId = record.operationId,
            action = if (record.stateVersion == 0L) "OPERATION_REGISTERED" else "OPERATION_STATE_CHANGED",
            actorId = record.initiatorId,
            occurredAtUtc = record.updatedAtUtc,
            outcome = record.state.name,
            details = mapOf(
                "operation_type" to record.operationType,
                "state_version" to record.stateVersion.toString(),
                "core_instance_id" to record.coreInstanceId
            )
        )
        val digest = auditRecordDigest(previous, audit)
        val values = ContentValues().apply {
            put("audit_id", audit.auditId)
            put("operation_id", audit.operationId)
            put("action", audit.action)
            put("actor_id", audit.actorId)
            put("occurred_at_utc", audit.occurredAtUtc.toString())
            put("outcome", audit.outcome)
            put("details_json", canonicalAuditDetails(audit.details))
            put("previous_digest", previous)
            put("record_digest", digest)
        }
        db.insertOrThrow("audit_records", null, values)
    }

    @Synchronized
    override fun loadOperations(): List<OperationRecord> =
        readableDatabase.rawQuery(
            "SELECT operation_id,operation_type,definition_version,initiator_id,core_instance_id,input_digest,correlation_id,state,state_version,created_at_utc,updated_at_utc,started_at_utc,completed_at_utc,result_code,restrictions_json FROM operation_records ORDER BY created_at_utc ASC",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val restrictionsJson = org.json.JSONArray(cursor.getString(14))
                    val restrictions = (0 until restrictionsJson.length()).map { restrictionsJson.getString(it) }.toSet()
                    add(OperationRecord(
                        operationId = cursor.getString(0),
                        operationType = cursor.getString(1),
                        definitionVersion = cursor.getString(2),
                        initiatorId = cursor.getString(3),
                        coreInstanceId = cursor.getString(4),
                        inputDigest = cursor.getString(5),
                        correlationId = if (cursor.isNull(6)) null else cursor.getString(6),
                        state = OperationState.valueOf(cursor.getString(7)),
                        stateVersion = cursor.getLong(8),
                        createdAtUtc = Instant.parse(cursor.getString(9)),
                        updatedAtUtc = Instant.parse(cursor.getString(10)),
                        startedAtUtc = if (cursor.isNull(11)) null else Instant.parse(cursor.getString(11)),
                        completedAtUtc = if (cursor.isNull(12)) null else Instant.parse(cursor.getString(12)),
                        resultCode = if (cursor.isNull(13)) null else cursor.getString(13),
                        restrictions = restrictions
                    ))
                }
            }
        }


    @Synchronized
    override fun loadOperationTransitions(operationId: String): List<OperationTransitionRecord> =
        readableDatabase.rawQuery(
            "SELECT operation_id,state_version,state,changed_at_utc,result_code,restrictions_json FROM operation_transitions WHERE operation_id=? ORDER BY state_version ASC",
            arrayOf(operationId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val json = org.json.JSONArray(cursor.getString(5))
                    val restrictions = (0 until json.length()).map { json.getString(it) }.toSet()
                    add(OperationTransitionRecord(
                        operationId = cursor.getString(0),
                        stateVersion = cursor.getLong(1),
                        state = OperationState.valueOf(cursor.getString(2)),
                        changedAtUtc = Instant.parse(cursor.getString(3)),
                        resultCode = if (cursor.isNull(4)) null else cursor.getString(4),
                        restrictions = restrictions
                    ))
                }
            }
        }



    private fun createAuditTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS audit_records(
            sequence_id INTEGER PRIMARY KEY AUTOINCREMENT,
            audit_id TEXT NOT NULL UNIQUE,
            operation_id TEXT NOT NULL,
            action TEXT NOT NULL,
            actor_id TEXT NOT NULL,
            occurred_at_utc TEXT NOT NULL,
            outcome TEXT NOT NULL,
            details_json TEXT NOT NULL,
            previous_digest TEXT NOT NULL,
            record_digest TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audit_records_operation ON audit_records(operation_id, sequence_id)")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS trg_audit_no_update
            BEFORE UPDATE ON audit_records BEGIN
            SELECT RAISE(ABORT, 'AUDIT_APPEND_ONLY');
        END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS trg_audit_no_delete
            BEFORE DELETE ON audit_records BEGIN
            SELECT RAISE(ABORT, 'AUDIT_APPEND_ONLY');
        END""")
    }

    private fun canonicalAuditDetails(details: Map<String, String>): String =
        org.json.JSONObject().apply {
            details.toSortedMap().forEach { (key, value) -> put(key, value) }
        }.toString()

    private fun auditRecordDigest(previousDigest: String, record: AuditRecord): String {
        val payload = listOf(
            previousDigest,
            record.auditId,
            record.operationId,
            record.action,
            record.actorId,
            record.occurredAtUtc.toString(),
            record.outcome,
            canonicalAuditDetails(record.details)
        ).joinToString("\u001f")
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun readAuditRecord(cursor: android.database.Cursor): AuditRecord {
        val json = org.json.JSONObject(cursor.getString(6))
        val details = json.keys().asSequence().associateWith { json.getString(it) }
        return AuditRecord(
            auditId = cursor.getString(0),
            operationId = cursor.getString(1),
            action = cursor.getString(2),
            actorId = cursor.getString(3),
            occurredAtUtc = Instant.parse(cursor.getString(4)),
            outcome = cursor.getString(5),
            details = details
        )
    }

    @Synchronized
    fun verifyAuditIntegrity(): Boolean =
        readableDatabase.rawQuery(
            "SELECT audit_id,operation_id,action,actor_id,occurred_at_utc,outcome,details_json,previous_digest,record_digest FROM audit_records ORDER BY sequence_id ASC",
            null
        ).use { cursor ->
            var expectedPrevious = ""
            while (cursor.moveToNext()) {
                val json = org.json.JSONObject(cursor.getString(6))
                val details = json.keys().asSequence().associateWith { json.getString(it) }
                val record = AuditRecord(
                    auditId = cursor.getString(0),
                    operationId = cursor.getString(1),
                    action = cursor.getString(2),
                    actorId = cursor.getString(3),
                    occurredAtUtc = Instant.parse(cursor.getString(4)),
                    outcome = cursor.getString(5),
                    details = details
                )
                val storedPrevious = cursor.getString(7)
                val storedDigest = cursor.getString(8)
                if (storedPrevious != expectedPrevious ||
                    storedDigest != auditRecordDigest(expectedPrevious, record)
                ) return@use false
                expectedPrevious = storedDigest
            }
            true
        }

    @Synchronized
    override fun append(record: AuditRecord): CoreResult<AuditRecord> {
        if (record.auditId.isBlank() || record.operationId.isBlank() || record.actorId.isBlank() ||
            record.action.isBlank() || record.outcome.isBlank()
        ) return CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR, "AUDIT_RECORD_INVALID"))
        val db = writableDatabase
        if (!verifyAuditIntegrity()) {
            return CoreResult.Rejected(CoreError(CoreErrorCode.INTEGRITY_ERROR, "AUDIT_CHAIN_INVALID"))
        }
        db.beginTransaction()
        return try {
            val previous = db.rawQuery(
                "SELECT record_digest FROM audit_records ORDER BY sequence_id DESC LIMIT 1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "" }
            val immutable = record.copy(details = record.details.toMap())
            val digest = auditRecordDigest(previous, immutable)
            val values = ContentValues().apply {
                put("audit_id", immutable.auditId)
                put("operation_id", immutable.operationId)
                put("action", immutable.action)
                put("actor_id", immutable.actorId)
                put("occurred_at_utc", immutable.occurredAtUtc.toString())
                put("outcome", immutable.outcome)
                put("details_json", canonicalAuditDetails(immutable.details))
                put("previous_digest", previous)
                put("record_digest", digest)
            }
            db.insertOrThrow("audit_records", null, values)
            db.setTransactionSuccessful()
            CoreResult.Success(immutable)
        } catch (_: Exception) {
            CoreResult.Rejected(CoreError(CoreErrorCode.INTEGRITY_ERROR, "AUDIT_APPEND_FAILED"))
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun recordsForOperation(operationId: String): List<AuditRecord> =
        readableDatabase.rawQuery(
            "SELECT audit_id,operation_id,action,actor_id,occurred_at_utc,outcome,details_json FROM audit_records WHERE operation_id=? ORDER BY sequence_id ASC",
            arrayOf(operationId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(readAuditRecord(cursor))
            }
        }



    private fun createQualityAssessmentTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS quality_assessments(
            observation_id TEXT PRIMARY KEY NOT NULL,
            status TEXT NOT NULL,
            assessed_at_utc TEXT NOT NULL,
            reasons_json TEXT NOT NULL,
            field_statuses_json TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_quality_assessed_at ON quality_assessments(assessed_at_utc)")
    }

    @Synchronized
    fun saveQualityAssessment(assessment: DataQualityAssessment): CoreResult<DataQualityAssessment> {
        if (assessment.observationId.isBlank()) {
            return CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR, "QUALITY_ASSESSMENT_INVALID"))
        }
        return try {
            val values = ContentValues().apply {
                put("observation_id", assessment.observationId)
                put("status", assessment.status.name)
                put("assessed_at_utc", assessment.assessedAtUtc.toString())
                put("reasons_json", org.json.JSONArray(assessment.reasons.sorted()).toString())
                put("field_statuses_json", org.json.JSONObject().apply {
                    assessment.fieldStatuses.toSortedMap().forEach { (field, status) -> put(field, status.name) }
                }.toString())
            }
            val insertedId = writableDatabase.insertWithOnConflict(
                "quality_assessments", null, values, SQLiteDatabase.CONFLICT_REPLACE
            )
            if (insertedId < 0L) {
                return CoreResult.Rejected(CoreError(CoreErrorCode.INTERNAL_ERROR, "QUALITY_ASSESSMENT_PERSIST_FAILED"))
            }
            CoreResult.Success(assessment.copy(
                reasons = assessment.reasons.toSet(),
                fieldStatuses = assessment.fieldStatuses.toMap()
            ))
        } catch (_: Exception) {
            CoreResult.Rejected(CoreError(CoreErrorCode.INTERNAL_ERROR, "QUALITY_ASSESSMENT_PERSIST_FAILED"))
        }
    }

    @Synchronized
    fun qualityAssessmentForLatestSample(): DataQualityAssessment? {
        val observationId = readableDatabase.rawQuery(
            "SELECT observation_id FROM samples WHERE observation_id IS NOT NULL ORDER BY captured_ms DESC,id DESC LIMIT 1",
            null
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: return null
        return readableDatabase.rawQuery(
            "SELECT observation_id,status,assessed_at_utc,reasons_json,field_statuses_json FROM quality_assessments WHERE observation_id=?",
            arrayOf(observationId)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val reasonsJson = org.json.JSONArray(cursor.getString(3))
            val reasons = (0 until reasonsJson.length()).map { reasonsJson.getString(it) }.toSet()
            val fieldsJson = org.json.JSONObject(cursor.getString(4))
            val fields = fieldsJson.keys().asSequence().associateWith {
                DataQualityStatus.valueOf(fieldsJson.getString(it))
            }
            DataQualityAssessment(
                observationId = cursor.getString(0),
                status = DataQualityStatus.valueOf(cursor.getString(1)),
                assessedAtUtc = Instant.parse(cursor.getString(2)),
                reasons = reasons,
                fieldStatuses = fields
            )
        }
    }

    private fun createUpdateInstallStateTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS update_install_states(
            version TEXT PRIMARY KEY NOT NULL,
            package_digest TEXT NOT NULL,
            state TEXT NOT NULL,
            reason_code TEXT,
            updated_at_utc TEXT NOT NULL
        )""")
    }

    data class PersistedUpdateInstallState(
        val version: String,
        val packageDigest: String,
        val state: String,
        val reasonCode: String?,
        val updatedAtUtc: Instant
    )

    @Synchronized
    fun updateInstallState(version: String): PersistedUpdateInstallState? =
        readableDatabase.rawQuery(
            "SELECT version,package_digest,state,reason_code,updated_at_utc FROM update_install_states WHERE version=?",
            arrayOf(version)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else PersistedUpdateInstallState(
                cursor.getString(0), cursor.getString(1), cursor.getString(2),
                if (cursor.isNull(3)) null else cursor.getString(3),
                Instant.parse(cursor.getString(4))
            )
        }

    /**
     * Durable, audited PackageInstaller lifecycle. A terminal callback is accepted
     * only for a version already persisted as APPLYING before PackageInstaller.commit().
     */
    @Synchronized
    fun saveUpdateInstallState(
        version: String,
        packageDigest: String,
        state: String,
        reasonCode: String? = null
    ): Boolean {
        if (version.isBlank() || !packageDigest.matches(Regex("^[a-fA-F0-9]{64}$")) ||
            state !in setOf("APPLYING", "APPLIED", "REJECTED")
        ) return false
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (!verifyAuditIntegrity()) return false
            val previous = updateInstallState(version)
            if (state == "APPLYING" && previous?.state == "APPLYING") return false
            if (state != "APPLYING" &&
                (previous?.state != "APPLYING" || !previous.packageDigest.equals(packageDigest, true))
            ) return false

            val now = Instant.now()
            val values = ContentValues().apply {
                put("version", version)
                put("package_digest", packageDigest.lowercase())
                put("state", state)
                put("reason_code", reasonCode)
                put("updated_at_utc", now.toString())
            }
            db.insertWithOnConflict(
                "update_install_states", null, values, SQLiteDatabase.CONFLICT_REPLACE
            )

            val previousDigest = db.rawQuery(
                "SELECT record_digest FROM audit_records ORDER BY sequence_id DESC LIMIT 1", null
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "" }
            val audit = AuditRecord(
                auditId = java.util.UUID.randomUUID().toString(),
                operationId = "update:$version",
                action = "UPDATE_INSTALL_STATE_CHANGED",
                actorId = "android-package-installer",
                occurredAtUtc = now,
                outcome = state,
                details = mapOf(
                    "package_digest" to packageDigest.lowercase(),
                    "reason_code" to (reasonCode ?: "")
                )
            )
            val auditValues = ContentValues().apply {
                put("audit_id", audit.auditId)
                put("operation_id", audit.operationId)
                put("action", audit.action)
                put("actor_id", audit.actorId)
                put("occurred_at_utc", audit.occurredAtUtc.toString())
                put("outcome", audit.outcome)
                put("details_json", canonicalAuditDetails(audit.details))
                put("previous_digest", previousDigest)
                put("record_digest", auditRecordDigest(previousDigest, audit))
            }
            db.insertOrThrow("audit_records", null, auditValues)
            db.setTransactionSuccessful()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            db.endTransaction()
        }
    }

    private fun createConfigurationTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS configuration_snapshots(
            configuration_id TEXT PRIMARY KEY NOT NULL,
            schema_version TEXT NOT NULL,
            version INTEGER NOT NULL,
            values_json TEXT NOT NULL,
            digest TEXT NOT NULL,
            created_at_utc TEXT NOT NULL,
            updated_at_utc TEXT NOT NULL
        )""")
    }

    @Synchronized
    override fun current(configurationId: String): ConfigurationSnapshot? =
        readableDatabase.rawQuery(
            "SELECT configuration_id,schema_version,version,values_json,digest,created_at_utc,updated_at_utc FROM configuration_snapshots WHERE configuration_id=?",
            arrayOf(configurationId)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else {
                val json = org.json.JSONObject(cursor.getString(3))
                val values = json.keys().asSequence().associateWith { json.getString(it) }
                ConfigurationSnapshot(
                    configurationId = cursor.getString(0),
                    schemaVersion = cursor.getString(1),
                    version = cursor.getLong(2),
                    values = values,
                    digest = cursor.getString(4),
                    createdAtUtc = Instant.parse(cursor.getString(5)),
                    updatedAtUtc = Instant.parse(cursor.getString(6))
                )
            }
        }

    @Synchronized
    override fun replace(expectedVersion: Long, snapshot: ConfigurationSnapshot): CoreResult<ConfigurationSnapshot> {
        if (snapshot.configurationId.isBlank() || snapshot.schemaVersion.isBlank() || snapshot.digest.isBlank() ||
            snapshot.version != expectedVersion + 1
        ) return CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR, "CONFIGURATION_INVALID"))
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val actual = db.rawQuery(
                "SELECT version FROM configuration_snapshots WHERE configuration_id=?",
                arrayOf(snapshot.configurationId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            if (actual != expectedVersion) {
                CoreResult.Rejected(CoreError(CoreErrorCode.CONFLICT, "CONFIGURATION_VERSION_CONFLICT"))
            } else {
                val updated = snapshot.copy(values = snapshot.values.toMap(), updatedAtUtc = Instant.now())
                val valuesJson = org.json.JSONObject().apply {
                    updated.values.toSortedMap().forEach { (key, value) -> put(key, value) }
                }.toString()
                val values = ContentValues().apply {
                    put("configuration_id", updated.configurationId)
                    put("schema_version", updated.schemaVersion)
                    put("version", updated.version)
                    put("values_json", valuesJson)
                    put("digest", updated.digest)
                    put("created_at_utc", updated.createdAtUtc.toString())
                    put("updated_at_utc", updated.updatedAtUtc.toString())
                }
                db.insertWithOnConflict(
                    "configuration_snapshots", null, values, SQLiteDatabase.CONFLICT_REPLACE
                )
                db.setTransactionSuccessful()
                CoreResult.Success(updated)
            }
        } catch (_: Exception) {
            CoreResult.Rejected(CoreError(CoreErrorCode.INTEGRITY_ERROR, "CONFIGURATION_PERSIST_FAILED"))
        } finally {
            db.endTransaction()
        }
    }

    fun closeForMaintenance() = synchronized(this) { close() }

    companion object {
        const val SCHEMA_VERSION = 13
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
