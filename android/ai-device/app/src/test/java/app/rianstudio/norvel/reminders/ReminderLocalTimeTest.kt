package app.rianstudio.norvel.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.reminders.reminderMoments
import app.rianstudio.norvel.core.reminders.reviewTime
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class ReminderLocalTimeTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val halfPastTwo = LocalTime.of(2, 30)

    @Test fun gapAndOverlapRequireExplicitLocalTimeDecision() {
        assertTrue(reminderMoments(LocalDate.of(2026, 3, 29), halfPastTwo, berlin).isEmpty())
        val choices = reminderMoments(LocalDate.of(2026, 10, 25), halfPastTwo, berlin)
        assertEquals(listOf("2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z"),
            choices.map { Instant.ofEpochMilli(it.at).toString() })
        assertTrue(reviewTime(choices[0].at, berlin).endsWith("(UTC+02:00)"))
        assertTrue(reviewTime(choices[1].at, berlin).endsWith("(UTC+01:00)"))
    }

    @Test fun storedInstantSurvivesMidnightAndHalfHourOffsets() {
        val india = ZoneId.of("Asia/Kolkata")
        val at = reminderMoments(LocalDate.of(2026, 11, 24), LocalTime.MIDNIGHT, india).single().at
        assertEquals("2026-11-23T18:30:00Z", Instant.ofEpochMilli(at).toString())
        assertTrue(reviewTime(at, india).endsWith("(UTC+05:30)"))
        assertTrue(reviewTime(at, ZoneId.of("UTC")).endsWith("(UTC+00:00)"))
    }
}
