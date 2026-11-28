package com.evolute.telemetrypro.data

object TripRouteGeometry {
    fun splitAtGaps(
        points: List<TripRoutePoint>,
        maxGapMs: Long = 90_000L
    ): List<List<TripRoutePoint>> {
        require(maxGapMs >= 0L)
        if (points.isEmpty()) return emptyList()
        val segments = mutableListOf<MutableList<TripRoutePoint>>()
        var current = mutableListOf<TripRoutePoint>()
        var previousAt: Long? = null
        points.forEach { point ->
            val previous = previousAt
            if (previous != null && point.capturedAtMs - previous > maxGapMs) {
                if (current.isNotEmpty()) segments += current
                current = mutableListOf()
            }
            current += point
            previousAt = point.capturedAtMs
        }
        if (current.isNotEmpty()) segments += current
        return segments
    }
}
