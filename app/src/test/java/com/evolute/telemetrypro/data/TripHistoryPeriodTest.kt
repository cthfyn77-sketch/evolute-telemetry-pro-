package com.evolute.telemetrypro.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TripHistoryPeriodTest {
    private val zone = ZoneId.of("Europe/Moscow")

    private fun at(date: LocalDate, hour: Int = 12): Long =
        date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun yesterdayAndTodayUseSeparateCalendarDays() {
        val today = LocalDate.of(2026, 12, 3)
        val now = at(today, 15)

        assertTrue(TripHistoryPeriod.includes(at(today.minusDays(1)), TripHistoryPeriod.Filter.YESTERDAY, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(today), TripHistoryPeriod.Filter.YESTERDAY, now, zone))
        assertTrue(TripHistoryPeriod.includes(at(today), TripHistoryPeriod.Filter.TODAY, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(today.minusDays(1)), TripHistoryPeriod.Filter.TODAY, now, zone))
    }

    @Test fun weekStartsOnMondayAndIncludesTheWholeCalendarWeek() {
        val today = LocalDate.of(2026, 12, 3) // Thursday
        val now = at(today, 15)

        assertTrue(TripHistoryPeriod.includes(at(LocalDate.of(2026, 11, 30)), TripHistoryPeriod.Filter.WEEK, now, zone))
        assertTrue(TripHistoryPeriod.includes(at(LocalDate.of(2026, 12, 6)), TripHistoryPeriod.Filter.WEEK, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(LocalDate.of(2026, 11, 29)), TripHistoryPeriod.Filter.WEEK, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(LocalDate.of(2026, 12, 7)), TripHistoryPeriod.Filter.WEEK, now, zone))
    }

    @Test fun monthUsesCalendarMonthBounds() {
        val today = LocalDate.of(2026, 12, 3)
        val now = at(today, 15)

        assertTrue(TripHistoryPeriod.includes(at(LocalDate.of(2026, 12, 1)), TripHistoryPeriod.Filter.MONTH, now, zone))
        assertTrue(TripHistoryPeriod.includes(at(LocalDate.of(2026, 12, 31)), TripHistoryPeriod.Filter.MONTH, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(LocalDate.of(2026, 11, 30)), TripHistoryPeriod.Filter.MONTH, now, zone))
        assertFalse(TripHistoryPeriod.includes(at(LocalDate.of(2027, 1, 1)), TripHistoryPeriod.Filter.MONTH, now, zone))
    }
}
