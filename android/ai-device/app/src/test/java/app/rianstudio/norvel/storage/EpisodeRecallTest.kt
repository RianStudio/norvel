package app.rianstudio.norvel.storage

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.chat.buildCompanionContext
import app.rianstudio.norvel.chat.extractCompressionResult

class EpisodeRecallTest {
    private val now = 1_765_000_000_000L

    @Test
    fun excludesSupersededEpisodesAndRanksMatchingTopicFirst() {
        val activeDentist = EpisodeMemory(
            episodeId = "ep-1",
            summary = "预约了周五上午十点去医院洗牙复查",
            emotion = "平静",
            topics = "医院,牙齿,复查",
            importance = 4,
            eventAt = now - 2 * 86_400_000L,
            createdAt = now - 2 * 86_400_000L,
            validFrom = now - 2 * 86_400_000L,
            status = EPISODE_STATUS_ACTIVE,
        )
        val supersededDentist = activeDentist.copy(
            episodeId = "ep-0",
            summary = "之前打算周三去看牙科",
            status = EPISODE_STATUS_SUPERSEDED,
            supersededAt = now - 86_400_000L,
            supersededBy = "ep-1",
        )
        val unrelatedCat = EpisodeMemory(
            episodeId = "ep-2",
            summary = "周末和朋友在公园喂了橘猫",
            emotion = "开心",
            topics = "公园,猫咪",
            importance = 5,
            eventAt = now - 86_400_000L,
            createdAt = now - 86_400_000L,
            validFrom = now - 86_400_000L,
            status = EPISODE_STATUS_ACTIVE,
        )

        val recalled = EpisodeRecall.recall(
            query = "明天上午几点去医院复查牙齿",
            episodes = listOf(supersededDentist, unrelatedCat, activeDentist),
            nowMillis = now,
        )
        assertEquals(listOf("ep-1"), recalled.map { it.episodeId })
    }

    @Test
    fun returnsEmptyWhenNoLexicalOverlap() {
        val ep = EpisodeMemory(
            episodeId = "ep-1",
            summary = "整理了季度财务报表与发票",
            emotion = "专注",
            topics = "工作,财务",
            importance = 5,
            eventAt = now,
            createdAt = now,
            validFrom = now,
            status = EPISODE_STATUS_ACTIVE,
        )
        val recalled = EpisodeRecall.recall("晚上吃火锅吗", listOf(ep), now)
        assertTrue(recalled.isEmpty())
    }

    @Test
    fun enforcesMaxItemsAndByteBudget() {
        val episodes = (1..8).map { i ->
            EpisodeMemory(
                episodeId = "ep-$i",
                summary = "周末爬山路线规划第${i}次讨论，带齐登山杖和防风外套：" + "山路".repeat(90),
                emotion = "期待",
                topics = "爬山,户外",
                importance = 3,
                eventAt = now - i * 86_400_000L,
                createdAt = now - i * 86_400_000L,
                validFrom = now - i * 86_400_000L,
                status = EPISODE_STATUS_ACTIVE,
            )
        }
        val recalled = EpisodeRecall.recall("周末爬山规划", episodes, now, maxItems = 5, maxBytes = 700)
        assertTrue(recalled.size in 1..2)
    }

    @Test
    fun buildCompanionContextInjectsPersonaAnchorsAndEpisodes() {
        val persona = PersonaProfile(
            slot = 1,
            coreTrait = "冷静、贴心但不夸张的伙伴",
            rapport = "记住用户喜欢直奔主题",
            styleAnchorsJson = encodeStyleAnchors(listOf(StyleAnchor("加班好累", "先歇会儿，晚饭吃了吗？"))),
            revision = 2L,
            updatedAt = now,
        )
        val ep = EpisodeMemory(
            episodeId = "ep-9",
            summary = "用户正在准备四月底的马拉松半马",
            emotion = "期待",
            topics = "跑步,马拉松",
            importance = 4,
            eventAt = now - 3 * 86_400_000L,
            createdAt = now - 3 * 86_400_000L,
            validFrom = now - 3 * 86_400_000L,
        )
        val messages = buildCompanionContext(
            instruction = "SYS",
            summary = "## 关于你\n住在北京",
            recent = emptyList(),
            prompt = "今晚跑步节奏怎么配速？",
            nowMillis = now,
            zoneId = ZoneId.of("Asia/Shanghai"),
            persona = persona,
            recalledEpisodes = listOf(ep),
        )
        assertTrue(messages[0].content.contains("冷静、贴心但不夸张的伙伴"))
        assertTrue(messages[0].content.contains("加班好累"))
        assertTrue(messages[1].content.contains("马拉松半马"))
    }

    @Test
    fun extractsCompressionEpisodesSafelyAndFallsBackOnInvalidJson() {
        val clean = extractCompressionResult("## 关于你\n喜欢安静看书\n")
        assertEquals("## 关于你\n喜欢安静看书", clean.summary)
        assertTrue(clean.episodes.isEmpty())

        val broken = extractCompressionResult(
            "## 关于你\n正常摘要正文\n<<<EPISODES_JSON>>>\n{not-valid-json\n<<<END_EPISODES_JSON>>>",
        )
        assertEquals("## 关于你\n正常摘要正文", broken.summary)
        assertTrue(broken.episodes.isEmpty())

        val valid = extractCompressionResult(
            "## 关于你\n已换到新公寓\n<<<EPISODES_JSON>>>\n```json\n[{\"summary\":\"搬入海淀新公寓\",\"emotion\":\"开心\",\"topics\":\"搬家,租房\",\"importance\":5,\"supersedes_hint\":\"旧出租屋\"}]\n```\n<<<END_EPISODES_JSON>>>",
        )
        assertEquals("## 关于你\n已换到新公寓", valid.summary)
        assertEquals(1, valid.episodes.size)
        assertEquals("搬入海淀新公寓", valid.episodes[0].summary)
        assertEquals(5, valid.episodes[0].importance)
        assertEquals("旧出租屋", valid.episodes[0].supersedesHint)
        assertFalse(valid.summary.contains("EPISODES_JSON"))
    }
}
