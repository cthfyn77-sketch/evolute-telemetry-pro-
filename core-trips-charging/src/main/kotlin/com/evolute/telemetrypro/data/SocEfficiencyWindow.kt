package com.evolute.telemetrypro.data

import java.util.ArrayDeque

/** Rolling mean of measured SOC-change observations only; never seeds synthetic efficiency values. */
class SocEfficiencyWindow {
    private val values = ArrayDeque<Double>(WINDOW_SIZE)
    private var measuredObservations = 0

    data class State(
        val kmPerSocPercent: Double?,
        val measuredObservations: Int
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

    fun reset() {
        values.clear()
        measuredObservations = 0
    }

    fun state(): State = State(
        kmPerSocPercent = values.takeIf { it.isNotEmpty() }?.average(),
        measuredObservations = measuredObservations
    )

    companion object {
        const val WINDOW_SIZE = 3
        private const val EPSILON = 0.0001
    }
}
