package com.evolute.telemetrypro.data

import org.json.JSONObject

/** Safe summary returned by the EVA Assist trip-search endpoint. No addresses or GPS points. */
data class ServerTripSummary(
    val travelId: Long?,
    val startedAtMs: Long?,
    val endedAtMs: Long?,
    val startSocPercent: Double?,
    val endSocPercent: Double?,
    val odometerFirstKm: Double?,
    val odometerLastKm: Double?
) {
    companion object {
        fun fromJson(json: JSONObject): ServerTripSummary {
            val segmentStartSeconds = json.longOrNull("segment_start_time")
            val segmentEndSeconds = json.longOrNull("segment_end_time")
            return ServerTripSummary(
                travelId = json.longOrNull("travel_id"),
                startedAtMs = json.longOrNull("start_date")
                    ?: segmentStartSeconds?.times(1_000L),
                endedAtMs = json.longOrNull("end_date")
                    ?: segmentEndSeconds?.times(1_000L),
                startSocPercent = json.doubleAt("battery", "first"),
                endSocPercent = json.doubleAt("battery", "last"),
                odometerFirstKm = json.doubleAt("odometer", "first"),
                odometerLastKm = json.doubleAt("odometer", "last")
            )
        }
    }
}

data class ServerTripsPage(
    val total: Int?,
    val offset: Int?,
    val limit: Int?,
    val rows: List<ServerTripSummary>
) {
    companion object {
        fun fromJson(json: JSONObject): ServerTripsPage {
            val rowsJson = json.optJSONArray("rows")
            val rows = buildList {
                if (rowsJson != null) {
                    for (index in 0 until rowsJson.length()) {
                        val row = rowsJson.optJSONObject(index) ?: continue
                        add(ServerTripSummary.fromJson(row))
                    }
                }
            }
            return ServerTripsPage(
                total = json.intOrNull("total"),
                offset = json.intOrNull("offset"),
                limit = json.intOrNull("limit"),
                rows = rows
            )
        }
    }
}

private fun JSONObject.longOrNull(key: String): Long? =
    if (isNull(key)) null else optLong(key).takeIf { it > 0L }

private fun JSONObject.intOrNull(key: String): Int? =
    if (isNull(key)) null else optInt(key).takeIf { it >= 0 }

private fun JSONObject.doubleAt(parent: String, key: String): Double? {
    val child = optJSONObject(parent) ?: return null
    if (child.isNull(key)) return null
    return child.optDouble(key, Double.NaN).takeIf { it.isFinite() }
}
