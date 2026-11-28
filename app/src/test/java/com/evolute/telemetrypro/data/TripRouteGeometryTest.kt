package com.evolute.telemetrypro.data

import org.junit.Assert.*
import org.junit.Test

class TripRouteGeometryTest {
    @Test fun routeDistanceRejectsNearDuplicatePoints() {
        val meters = distance(48.8566, 2.3522, 48.85661, 2.35221)
        assertTrue(meters < 5.0)
    }

    @Test fun routeDistanceAcceptsMeaningfulMovement() {
        val meters = distance(48.8566, 2.3522, 48.8570, 2.3522)
        assertTrue(meters > 30.0)
    }

    @Test fun routeSegmentsSplitOnlyAfterTelemetryGapOverNinetySeconds() {
        val points = listOf(
            TripRoutePoint(1_000L, 48.8566, 2.3522, null, null),
            TripRoutePoint(11_000L, 48.8567, 2.3522, null, null),
            TripRoutePoint(102_000L, 48.8570, 2.3522, null, null),
            TripRoutePoint(112_000L, 48.8571, 2.3522, null, null)
        )

        val segments = TripRouteGeometry.splitAtGaps(points)

        assertEquals(2, segments.size)
        assertEquals(listOf(1_000L, 11_000L), segments[0].map { it.capturedAtMs })
        assertEquals(listOf(102_000L, 112_000L), segments[1].map { it.capturedAtMs })
    }

    @Test fun routeSegmentationKeepsSinglePointsAndEmptyInput() {
        val point = TripRoutePoint(1_000L, 48.8566, 2.3522, null, null)

        assertTrue(TripRouteGeometry.splitAtGaps(emptyList()).isEmpty())
        assertEquals(listOf(listOf(point)), TripRouteGeometry.splitAtGaps(listOf(point)))
    }

    private fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return 6_371_000.0 * 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    }
}
