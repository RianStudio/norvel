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
            "2026-11-26（周四）晚上 19:13（时区 Asia/Shanghai，UTC+08:00）",
            formatUserClock(evening, shanghai),
        )

        assertEquals(
            "2026-11-26（周四）上午 11:13（时区 UTC，UTC+00:00）",
            formatUserClock(evening, ZoneOffset.UTC),
        )

        val la = ZoneId.of("America/Los_Angeles")
        assertEquals(
            "2026-11-26（周四）凌晨 03:13（时区 America/Los_Angeles，UTC-08:00）",
            formatUserClock(evening, la),
        )

        val india = ZoneId.of("Asia/Kolkata")
        assertEquals(
            "2026-11-26（周四）下午 16:43（时区 Asia/Kolkata，UTC+05:30）",
            formatUserClock(evening, india),
        )
    }

    @Test
    fun zhDayPeriodCoversAllHours() {
        val expected = mapOf(
            0 to "凌晨",
            4 to "凌晨",
            5 to "早上",
            8 to "早上",
            9 to "上午",
            11 to "上午",
            12 to "中午",
            13 to "中午",
            14 to "下午",
            17 to "下午",
            18 to "晚上",
            23 to "晚上",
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
            instruction = "指令",
            summary = "## 当前约定与未决事项\n明天上午交报告",
            recent = listOf(Exchange("t-1", "早上好", "早上好呀", at = t1)),
            prompt = "现在几点了？",
            nowMillis = now,
            zoneId = zone,
            includeTurnAnchor = true,
        )

        assertEquals("system", messages.first().role)
        assertTrue(messages.first().content.contains("用户所在时区当前时间：2026-11-26（周四）晚上 19:13（时区 Asia/Shanghai，UTC+08:00）"))
        assertTrue(messages.first().content.contains("切勿再进行 UTC/时区换算"))

        val background = messages[1]
        assertEquals("user", background.role)
        assertTrue(background.content.contains("第 1 轮：2026-11-26（周四）早上 08:30"))
        assertTrue(background.content.contains("当前本轮时间：2026-11-26（周四）晚上 19:13（时区 Asia/Shanghai，UTC+08:00）"))

        assertEquals("user", messages[2].role)
        assertEquals("早上好", messages[2].content)
        assertEquals("assistant", messages[3].role)
        assertEquals("早上好呀", messages[3].content)

        val anchor = messages[4]
        assertEquals("system", anchor.role)
        assertTrue(anchor.content.contains("当前本轮发送时间（用户所在时区，非 UTC）：2026-11-26（周四）晚上 19:13（时区 Asia/Shanghai，UTC+08:00）"))

        assertEquals("user", messages.last().role)
        assertEquals("现在几点了？", messages.last().content)

        val compressMessages = buildCompanionContext(
            instruction = "压缩指令",
            summary = "",
            recent = listOf(Exchange("t-1", "早上好", "早上好呀", at = t1)),
            prompt = "更新这份共同经历。",
            nowMillis = now,
            zoneId = zone,
            includeTurnAnchor = false,
        )
        assertFalse(compressMessages.drop(1).any { it.role == "system" })
    }
}
