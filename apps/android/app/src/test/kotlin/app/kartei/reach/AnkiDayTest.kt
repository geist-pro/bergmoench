// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.reach

import app.kartei.AnkiDay
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Anki's day starts at the rollover hour (4 am by default), not at midnight; the widget and reminder must agree with it. */
class AnkiDayTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun at(day: String, hour: Int) = ZonedDateTime.of(LocalDate.parse(day).atTime(hour, 0), berlin)

    @Test fun rolloverHourComesFromNextDayAt() {
        assertEquals(4, AnkiDay.rolloverHour(at("2026-12-12", 4).toEpochSecond(), berlin))
        assertEquals(0, AnkiDay.rolloverHour(at("2026-12-12", 0).toEpochSecond(), berlin))
    }

    @Test fun beforeTheRolloverItIsStillYesterday() {
        assertEquals(LocalDate.parse("2026-12-11"), AnkiDay.today(at("2026-12-12", 2), 4))
        assertEquals(LocalDate.parse("2026-12-12"), AnkiDay.today(at("2026-12-12", 5), 4))
        assertEquals(LocalDate.parse("2026-12-12"), AnkiDay.today(at("2026-12-12", 2), 0))
    }

    @Test fun aSnapshotKnowsItsRollover() {
        val snap = Snapshot(day = LocalDate.parse("2026-12-11"), cards = 12, minutes = 2, secondsPerCard = 8.0, studied = emptySet(), rolloverHour = 4)
        val back = Snapshot.decode(snap.encode())!!
        assertEquals(4, back.rolloverHour)
        // 2 am on the 12th is still Anki's 11th: the count written at 11 pm is live, not "About".
        val today = back.today(at("2026-12-12", 2))
        assertEquals(snap.day, today)
        val text = reminderFor(back, today)!!
        assertFalse(text.title.startsWith("About"))
        // after 4 am it is a new day
        assertEquals(LocalDate.parse("2026-12-12"), back.today(at("2026-12-12", 5)))
    }

    @Test fun anOldSnapshotFallsBackToTheCalendarDay() {
        val old = Snapshot.decode("kartei-snapshot 1\nday=20000\ncards=1\nminutes=1\nspc=8.0\nstudied=\nforecast=\n")!!
        assertEquals(null, old.rolloverHour)
        assertEquals(LocalDate.parse("2026-12-12"), old.today(at("2026-12-12", 2)))
        assertTrue(old.encode().lines().none { it.startsWith("rollover=") })
    }
}
