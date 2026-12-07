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
            coreTrait = "Calm, warm, grounded companion",
            rapport = "Prefers direct answers first",
            styleAnchorsJson = encodeStyleAnchors(listOf(StyleAnchor("Exhausted from overtime", "Take a breather first. Have you eaten dinner yet?"))),
            revision = 2L,
            updatedAt = now,
        )
        val ep = EpisodeMemory(
            episodeId = "ep-9",
            summary = "User is training for a late-April half marathon",
            emotion = "Anticipation",
            topics = "running,marathon",
            importance = 4,
            eventAt = now - 3 * 86_400_000L,
            createdAt = now - 3 * 86_400_000L,
            validFrom = now - 3 * 86_400_000L,
        )
        val messages = buildCompanionContext(
            instruction = "SYS",
            summary = "## About You\nLives in Beijing",
            recent = emptyList(),
            prompt = "What pace should I aim for tonight?",
            nowMillis = now,
            zoneId = ZoneId.of("Asia/Shanghai"),
            persona = persona,
            recalledEpisodes = listOf(ep),
        )
        assertTrue(messages[0].content.contains("Calm, warm, grounded companion"))
        assertTrue(messages[0].content.contains("Exhausted from overtime"))
        assertTrue(messages[1].content.contains("half marathon"))
    }

    @Test
    fun extractsCompressionEpisodesSafelyAndFallsBackOnInvalidJson() {
        val clean = extractCompressionResult("## About You\nEnjoys quiet reading\n")
        assertEquals("## About You\nEnjoys quiet reading", clean.summary)
        assertTrue(clean.episodes.isEmpty())

        val broken = extractCompressionResult(
            "## About You\nRegular summary body\n<<<EPISODES_JSON>>>\n{not-valid-json\n<<<END_EPISODES_JSON>>>",
        )
        assertEquals("## About You\nRegular summary body", broken.summary)
        assertTrue(broken.episodes.isEmpty())

        val valid = extractCompressionResult(
            "## About You\nMoved into a new apartment\n<<<EPISODES_JSON>>>\n```json\n[{\"summary\":\"Moved into new Westside apartment\",\"emotion\":\"Happy\",\"topics\":\"moving,renting\",\"importance\":5,\"supersedes_hint\":\"Old rental apartment\"}]\n```\n<<<END_EPISODES_JSON>>>",
        )
        assertEquals("## About You\nMoved into a new apartment", valid.summary)
        assertEquals(1, valid.episodes.size)
        assertEquals("Moved into new Westside apartment", valid.episodes[0].summary)
        assertEquals(5, valid.episodes[0].importance)
        assertEquals("Old rental apartment", valid.episodes[0].supersedesHint)
        assertFalse(valid.summary.contains("EPISODES_JSON"))
    }

    @Test
    fun recallsAcrossEnglishSpanishGermanFrenchJapaneseAndKorean() {
        val spanish = EpisodeMemory(
            episodeId = "ep-es",
            summary = "Visitamos un café en Madrid por la mañana para estudiar español.",
            emotion = "Alegre",
            topics = "españa,café",
            importance = 4,
            eventAt = now - 86_400_000L,
            createdAt = now - 86_400_000L,
            validFrom = now - 86_400_000L,
        )
        val german = EpisodeMemory(
            episodeId = "ep-de",
            summary = "Spaziergang durch die Münchner Altstadt und heiße Straße im Sommer.",
            emotion = "Ruhig",
            topics = "münchen,straße",
            importance = 4,
            eventAt = now - 2 * 86_400_000L,
            createdAt = now - 2 * 86_400_000L,
            validFrom = now - 2 * 86_400_000L,
        )
        val french = EpisodeMemory(
            episodeId = "ep-fr",
            summary = "Réunion avec le garçon au café près de l'école.",
            emotion = "Calme",
            topics = "français,école",
            importance = 4,
            eventAt = now - 3 * 86_400_000L,
            createdAt = now - 3 * 86_400_000L,
            validFrom = now - 3 * 86_400_000L,
        )
        val japanese = EpisodeMemory(
            episodeId = "ep-ja",
            summary = "渋谷のカフェで日本語のノートを整理しました。",
            emotion = "集中",
            topics = "東京,カフェ",
            importance = 4,
            eventAt = now - 4 * 86_400_000L,
            createdAt = now - 4 * 86_400_000L,
            validFrom = now - 4 * 86_400_000L,
        )
        val korean = EpisodeMemory(
            episodeId = "ep-ko",
            summary = "주말에 한강 공원에서 친구와 달리기를 했습니다.",
            emotion = "상쾌함",
            topics = "주말,달리기",
            importance = 4,
            eventAt = now - 5 * 86_400_000L,
            createdAt = now - 5 * 86_400_000L,
            validFrom = now - 5 * 86_400_000L,
        )
        val pool = listOf(spanish, german, french, japanese, korean)

        // Diacritics / eszett fold cleanly when queried with plain ASCII letters.
        assertEquals("ep-es", EpisodeRecall.recall("cafe madrid manana", pool, now).first().episodeId)
        assertEquals("ep-de", EpisodeRecall.recall("munchen strasse", pool, now).first().episodeId)
        assertEquals("ep-fr", EpisodeRecall.recall("garcon ecole", pool, now).first().episodeId)

        // Japanese hiragana/katakana + kanji and Korean Hangul inflected forms recall accurately.
        assertEquals("ep-ja", EpisodeRecall.recall("渋谷 カフェ ノート", pool, now).first().episodeId)
        assertEquals("ep-ko", EpisodeRecall.recall("한강 공원 달리기", pool, now).first().episodeId)
    }
}
