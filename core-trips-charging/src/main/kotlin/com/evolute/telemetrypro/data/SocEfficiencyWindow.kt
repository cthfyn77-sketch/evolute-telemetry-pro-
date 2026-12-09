package com.evolute.telemetrypro.data

import java.util.ArrayDeque

/** Rolling efficiency window; callers may seed it or use only measured observations. */
internal class SocEfficiencyWindow(
    private val seedWithDefault: Boolean = true
) {
    private val values = ArrayDeque<Double>(WINDOW_SIZE)
    private var measuredObservations = 0

    init {
        if (seedWithDefault) repeat(WINDOW_SIZE) { values.addLast(DEFAULT_KM_PER_SOC_PERCENT) }
    }

    data class State(
        val kmPerSocPercent: Double,
        val measuredObservations: Int,
        val usesInitialBaseline: Boolean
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
        if (seedWithDefault) repeat(WINDOW_SIZE) { values.addLast(DEFAULT_KM_PER_SOC_PERCENT) }
        measuredObservations = 0
    }

    fun state(): State {
        val value = values.takeIf { it.isNotEmpty() }?.average() ?: DEFAULT_KM_PER_SOC_PERCENT
        val usesInitialBaseline = if (seedWithDefault) {
            measuredObservations < WINDOW_SIZE
        } else {
            values.isEmpty()
        }
        return State(value, measuredObservations, usesInitialBaseline)
    }

    companion object {
        const val WINDOW_SIZE = 3
        const val DEFAULT_KM_PER_SOC_PERCENT = 3.5
        private const val EPSILON = 0.0001
    }
}
