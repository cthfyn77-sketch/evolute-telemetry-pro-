package com.evolute.telemetrypro.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Calendar-period filter for completed trips; trip ownership is determined by its start date. */
object TripHistoryPeriod {
    enum class Filter(val label: String) {
        YESTERDAY("Вчера"),
        TODAY("Сегодня"),
        WEEK("Неделя"),
        MONTH("Месяц")
    }

    fun includes(
        tripStartedAtMs: Long,
        filter: Filter,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): Boolean {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val tripDate = Instant.ofEpochMilli(tripStartedAtMs).atZone(zoneId).toLocalDate()
        val (from, untilExclusive) = when (filter) {
            Filter.YESTERDAY -> today.minusDays(1) to today
            Filter.TODAY -> today to today.plusDays(1)
            Filter.WEEK -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                monday to monday.plusWeeks(1)
            }
            Filter.MONTH -> {
                val firstDay = today.withDayOfMonth(1)
                firstDay to firstDay.plusMonths(1)
            }
        }
        return !tripDate.isBefore(from) && tripDate.isBefore(untilExclusive)
    }
}
