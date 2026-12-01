package com.evolute.telemetrypro.data

import java.util.ArrayDeque

/**
 * Shared rolling SOC-efficiency model used by range, trip-efficiency and
 * battery-consumption calculations.
 *
 * The eight slots start with the vehicle's OEM range/SOC ratio. Each valid
 * real driving observation replaces exactly one oldest slot. Without an OEM
 * baseline, only real observations are averaged until the window fills.
 */
internal class SocEfficiencyWindow(
    initialKmPerSocPercent: Double?
) {
    private val values = ArrayDeque<Double>(WINDOW_SIZE)
    private var measuredObservations = 0

    init {
        val baseline = initialKmPerSocPercent
            ?.takeIf { it.isFinite() && it > EPSILON }
        if (baseline != null) repeat(WINDOW_SIZE) { values.addLast(baseline) }
    }

    data class State(
        val kmPerSocPercent: Double?,
        val measuredObservations: Int,
        val usesOemBaseline: Boolean
    )

    fun add(distanceKm: Double, socDropPercent: Double): State {
        if (distanceKm.isFinite() && socDropPercent.isFinite() &&
            distanceKm > EPSILON && socDropPercent > EPSILON
        ) {
            val rate = distanceKm / socDropPercent
            if (rate.isFinite() && rate > EPSILON) {
                if (values.size == WINDOW_SIZE) values.removeFirst()
                values.addLast(rate)
                measuredObservations = (measuredObservations + 1).coerceAtMost(WINDOW_SIZE)
            }
        }
        return state()
    }

    fun state(): State {
        val average = values.takeIf { it.isNotEmpty() }?.average()
            ?.takeIf { it.isFinite() && it > EPSILON }
        return State(
            kmPerSocPercent = average,
            measuredObservations = measuredObservations,
            usesOemBaseline = values.size == WINDOW_SIZE && measuredObservations < WINDOW_SIZE
        )
    }

    companion object {
        const val WINDOW_SIZE = 8
        private const val EPSILON = 0.0001
    }
}
