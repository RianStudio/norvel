package app.rianstudio.norvel.reminders

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderPolicyTest {
    private fun at(text: String) = Instant.parse(text).toEpochMilli()

    @Test fun quietHoursWrapAndMinimumSpacingCanMoveIntoNextDay() {
        val zone = ZoneId.of("Asia/Shanghai")
        val before = at("2026-11-23T13:55:00Z")
        val morning = at("2026-11-24T00:00:00Z")
        val policy = ReminderPolicy(enabled = true)
        assertEquals(before, policy.allowedAt(before, before, 0, zone))
        assertEquals(morning, policy.allowedAt(before, before, before - 30 * 60_000L, zone))
        assertEquals(morning, policy.allowedAt(morning, before, 0, zone))
        assertEquals(before, policy.allowedAt(before - 10, before, before + 20, zone))
        assertEquals(before + 60_000, policy.copy(quietStart = 0, quietEnd = 0, gapMinutes = 1)
            .allowedAt(before, before, before, zone))
    }

    @Test fun springTransitionUsesLocalEndOfQuietHours() {
        val zone = ZoneId.of("Europe/Berlin")
        val time = at("2026-03-28T22:30:00Z")
        assertEquals(at("2026-03-29T06:00:00Z"), ReminderPolicy().allowedAt(time, time, 0, zone))
    }
}
