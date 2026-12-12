// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Anki's day starts at the rollover hour (4 am unless changed), not at midnight. Counts, the study calendar and
 * exam countdowns all follow that day, so between midnight and the rollover "today" is still the calendar's yesterday.
 */
object AnkiDay {
    /** The hour Anki's day starts, from SchedTimingToday.nextDayAt (seconds since the epoch). */
    fun rolloverHour(nextDayAt: Long, zone: ZoneId = ZoneId.systemDefault()): Int = Instant.ofEpochSecond(nextDayAt).atZone(zone).hour

    /** Anki's today: the calendar date [rolloverHour] hours ago. */
    fun today(now: ZonedDateTime = ZonedDateTime.now(), rolloverHour: Int): LocalDate = now.minusHours(rolloverHour.toLong()).toLocalDate()
}
