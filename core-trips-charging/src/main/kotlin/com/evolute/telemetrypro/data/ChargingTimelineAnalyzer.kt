package com.evolute.telemetrypro.data

/**
 * Reconstructs charge events conservatively from locally recorded SOC and the
 * cable-inserted flag. A cable connection alone never implies energy transfer:
 * transfer is only marked after a measurable SOC increase between two adjacent
 * online samples while the cable remains inserted.
 */
object ChargingTimelineAnalyzer {
    private const val MIN_SOC_INCREASE_PERCENT = 0.05

    enum class EventType { CABLE_CONNECTED, CHARGING_STARTED, CHARGING_ENDED }

    data class Event(val type: EventType, val atMs: Long)

    data class Period(
        val startedAtMs: Long,
        val endedAtMs: Long,
        /** False means the period is still open or was cut by a telemetry gap. */
        val completed: Boolean
    )

    data class Timeline(
        val events: List<Event>,
        val periods: List<Period>
    ) {
        companion object {
            fun empty() = Timeline(emptyList(), emptyList())
        }
    }

    fun analyze(input: List<SocSample>): Timeline {
        val samples = input.asSequence()
            .filter { it.online && it.capturedAtMs > 0L && it.soc.isFinite() && it.soc in 0.0..100.0 }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()
        if (samples.isEmpty()) return Timeline.empty()

        val events = mutableListOf<Event>()
        val periods = mutableListOf<Period>()
        var previous: SocSample? = null
        var cableConnected = false
        var energyStartAtMs: Long? = null
        var lastEnergyAtMs: Long? = null

        fun finishEnergyPeriod(completed: Boolean) {
            val start = energyStartAtMs ?: return
            val end = lastEnergyAtMs ?: start
            periods += Period(start, end, completed)
            if (completed) events += Event(EventType.CHARGING_ENDED, end)
            energyStartAtMs = null
            lastEnergyAtMs = null
        }

        for (sample in samples) {
            if (sample.gapBefore) {
                // A telemetry gap is not evidence that the cable was removed.
                // Keep the active energy period and cable state; only reset
                // adjacency so SOC changes across the unknown interval are ignored.
                previous = null
            }

            val adjacent = previous
            if (adjacent == null) {
                if (sample.charging && !cableConnected) {
                    events += Event(EventType.CABLE_CONNECTED, sample.capturedAtMs)
                }
                cableConnected = sample.charging
                previous = sample
                continue
            }

            if (!adjacent.charging && sample.charging) {
                events += Event(EventType.CABLE_CONNECTED, sample.capturedAtMs)
                cableConnected = true
            } else if (adjacent.charging && !sample.charging) {
                finishEnergyPeriod(completed = true)
                cableConnected = false
            }

            val validChargingPair = adjacent.charging && sample.charging && !sample.gapBefore
            val socIncrease = sample.soc - adjacent.soc
            if (validChargingPair && socIncrease >= MIN_SOC_INCREASE_PERCENT) {
                if (energyStartAtMs == null) {
                    energyStartAtMs = sample.capturedAtMs
                    events += Event(EventType.CHARGING_STARTED, sample.capturedAtMs)
                }
                lastEnergyAtMs = sample.capturedAtMs
            }
            previous = sample
        }

        finishEnergyPeriod(completed = false)
        return Timeline(events.sortedBy { it.atMs }, periods.sortedBy { it.startedAtMs })
    }
}
