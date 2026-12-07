package app.rianstudio.norvel.chat

import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.companion.Exchange

class CompanionTimeZoneTest {
    @Test
    fun formatUserClockIncludesPeriodOffsetAndZone() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val evening = ZonedDateTime.of(2026, 11, 26, 19, 13, 0, 0, shanghai).toInstant().toEpochMilli()
        assertEquals(
            "2026-11-26 (Thu) evening 19:13 (zone Asia/Shanghai, UTC+08:00)",
            formatUserClock(evening, shanghai),
        )

        assertEquals(
            "2026-11-26 (Thu) morning 11:13 (zone UTC, UTC+00:00)",
            formatUserClock(evening, ZoneOffset.UTC),
        )

        val la = ZoneId.of("America/Los_Angeles")
        assertEquals(
            "2026-11-26 (Thu) late night 03:13 (zone America/Los_Angeles, UTC-08:00)",
            formatUserClock(evening, la),
        )

        val india = ZoneId.of("Asia/Kolkata")
        assertEquals(
            "2026-11-26 (Thu) afternoon 16:43 (zone Asia/Kolkata, UTC+05:30)",
            formatUserClock(evening, india),
        )
    }

    @Test
    fun zhDayPeriodCoversAllHours() {
        val expected = mapOf(
            0 to "late night",
            4 to "late night",
            5 to "early morning",
            8 to "early morning",
            9 to "morning",
            11 to "morning",
            12 to "noon",
            13 to "noon",
            14 to "afternoon",
            17 to "afternoon",
            18 to "evening",
            23 to "evening",
        )
        for ((hour, label) in expected) {
            assertEquals("hour=$hour", label, zhDayPeriod(hour))
        }
    }

    @Test
    fun buildCompanionContextAnchorsUserZoneWithoutAlteringTurnText() {
        val zone = ZoneId.of("Asia/Shanghai")
        val t1 = ZonedDateTime.of(2026, 11, 26, 8, 30, 0, 0, zone).toInstant().toEpochMilli()
        val now = ZonedDateTime.of(2026, 11, 26, 19, 13, 0, 0, zone).toInstant().toEpochMilli()
        val messages = buildCompanionContext(
            instruction = "Instruction",
            summary = "## Current Commitments\nSubmit report tomorrow morning",
            recent = listOf(Exchange("t-1", "Good morning", "Morning!", at = t1)),
            prompt = "What time is it?",
            nowMillis = now,
            zoneId = zone,
            includeTurnAnchor = true,
        )

        assertEquals("system", messages.first().role)
        assertTrue(messages.first().content.contains("Current time in user's time zone: 2026-11-26 (Thu) evening 19:13 (zone Asia/Shanghai, UTC+08:00)"))
        assertTrue(messages.first().content.contains("do not convert to/from UTC"))

        val background = messages[1]
        assertEquals("user", background.role)
        assertTrue(background.content.contains("Turn 1: 2026-11-26 (Thu) early morning 08:30"))
        assertTrue(background.content.contains("Current turn time: 2026-11-26 (Thu) evening 19:13 (zone Asia/Shanghai, UTC+08:00)"))

        assertEquals("user", messages[2].role)
        assertEquals("Good morning", messages[2].content)
        assertEquals("assistant", messages[3].role)
        assertEquals("Morning!", messages[3].content)

        val anchor = messages[4]
        assertEquals("system", anchor.role)
        assertTrue(anchor.content.contains("Current turn timestamp (user's local time zone, not UTC): 2026-11-26 (Thu) evening 19:13 (zone Asia/Shanghai, UTC+08:00)"))

        assertEquals("user", messages.last().role)
        assertEquals("What time is it?", messages.last().content)

        val compressMessages = buildCompanionContext(
            instruction = "Compress instruction",
            summary = "",
            recent = listOf(Exchange("t-1", "Good morning", "Morning!", at = t1)),
            prompt = "Update this shared memory.",
            nowMillis = now,
            zoneId = zone,
            includeTurnAnchor = false,
        )
        assertFalse(compressMessages.drop(1).any { it.role == "system" })
    }
}
