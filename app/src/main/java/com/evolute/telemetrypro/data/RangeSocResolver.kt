package com.evolute.telemetrypro.data

/**
 * Selects the SOC used for the startup range estimate.
 * Prefer the newest trustworthy online reading. If none exists, use the
 * newest valid SOC persisted in the local database, even if marked offline.
 */
internal object RangeSocResolver {
    fun resolve(latest: TelemetrySnapshot?, samples: List<RangeEstimator.Sample>): Double? {
        fun validSoc(value: Double?): Double? =
            value?.takeIf { it.isFinite() && it in 0.0..100.0 }

        validSoc(latest?.takeIf { it.online }?.soc)?.let { return it }
        samples.asReversed().firstNotNullOfOrNull { sample ->
            if (sample.online) validSoc(sample.socPercent) else null
        }?.let { return it }
        return validSoc(latest?.soc)
    }
}
