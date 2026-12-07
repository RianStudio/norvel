package app.rianstudio.norvel.companion

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.rianstudio.norvel.core.speech.SpeechQueueRunner
import app.rianstudio.norvel.core.speech.speechChunks

class CompanionChatHelperTest {
    @Test
    fun draftValidationEnforcesUtf8ByteLimitAfterTrim() {
        assertFalse(validCompanionDraft(""))
        assertFalse(validCompanionDraft("   \n\t  "))
        assertFalse(companionDraftTooLong("   "))

        val exactAscii = "a".repeat(MAX_COMPANION_PROMPT_BYTES)
        assertFalse(companionDraftTooLong("  $exactAscii  "))
        assertTrue(validCompanionDraft("  $exactAscii  "))

        val overAscii = "a".repeat(MAX_COMPANION_PROMPT_BYTES + 1)
        assertTrue(companionDraftTooLong(overAscii))
        assertFalse(validCompanionDraft(overAscii))

        val exactChinese = "\u6d4b".repeat(682) + "ab"
        assertFalse(companionDraftTooLong(" $exactChinese "))
        assertTrue(validCompanionDraft(" $exactChinese "))

        val overChinese = "\u6d4b".repeat(683)
        assertTrue(companionDraftTooLong(overChinese))
        assertFalse(validCompanionDraft(overChinese))
    }

    @Test
    fun monotonicProgressRejectsTruncatedOrDivergedUpdates() {
        assertTrue(isMonotonicProgress("", "First sentence."))
        assertTrue(isMonotonicProgress("First sentence.", "First sentence."))
        assertTrue(isMonotonicProgress("First sentence.", "First sentence. Second sentence."))
        assertFalse(isMonotonicProgress("First sentence.", ""))
        assertFalse(isMonotonicProgress("First sentence.", "First"))
        assertFalse(isMonotonicProgress("First sentence.", "Other reply."))
    }

    @Test
    fun summaryValidationEnforcesUtf8ByteLimitAndSurrogateSafety() {
        assertFalse(companionSummaryTooLong(""))
        assertTrue(validCompanionSummary(""))
        assertTrue(validCompanionSummary("   \n\t "))

        val exactSummary = "\u6d4b".repeat(1365) + "a"
        assertFalse(companionSummaryTooLong("  $exactSummary  "))
        assertTrue(validCompanionSummary("  $exactSummary  "))

        val overChinese = "\u6d4b".repeat(1366)
        assertTrue(companionSummaryTooLong(overChinese))
        assertFalse(validCompanionSummary(overChinese))

        val overAscii = "a".repeat(MAX_COMPANION_SUMMARY_BYTES + 1)
        assertTrue(companionSummaryTooLong(overAscii))
        assertFalse(validCompanionSummary(overAscii))

        assertFalse(validCompanionSummary("\uD800"))
    }

    @Test
    fun dialogueJsonRoundTripsSummaryAndDefaultsLegacyOmittedField() {
        val full = Dialogue(7L, listOf(Exchange("1", "Q", "A")), enabled = false, summary = "Shared memory raw text")
        assertEquals(full, full.toJson().dialogue())

        val legacy = JsonObject().apply {
            addProperty("revision", 5L)
            addProperty("enabled", true)
            add("recent", listOf(Exchange("1", "q", "a")).toJson())
        }
        assertEquals(Dialogue(5L, listOf(Exchange("1", "q", "a")), true, ""), legacy.dialogue())

        legacy.add("summary", JsonNull.INSTANCE)
        assertEquals(Dialogue(5L, listOf(Exchange("1", "q", "a")), true, ""), legacy.dialogue())
    }

    @Test
    fun hostUnavailableCodesIdentifyLockStorageAndAuthFailures() {
        for (code in listOf(
            "DEVICE_LOCKED",
            "KEY_UNAVAILABLE",
            "STORAGE_UNAVAILABLE",
            "UNAUTHENTICATED",
            "SESSION_EXPIRED",
            "REVOKED",
            "FORBIDDEN",
        )) {
            assertTrue(code, isHostUnavailableCode(code))
        }
        for (code in listOf(
            null,
            "FOLLOWUP_DISABLED",
            "CONVERSATION_BUSY",
            "NOTHING_TO_COMPRESS",
            "SUMMARY_TOO_LONG",
            "MODEL_AUTHENTICATION",
            "MODEL_TIMEOUT",
            "CONFLICT",
            "INVALID_REQUEST",
        )) {
            assertFalse(code.toString(), isHostUnavailableCode(code))
        }
    }

    @Test
    fun companionFailureMessageMapsStructuredCodesAndPreservesFallbacks() {
        val codes = listOf(
            "DEVICE_LOCKED",
            "KEY_UNAVAILABLE",
            "STORAGE_UNAVAILABLE",
            "UNAUTHENTICATED",
            "SESSION_EXPIRED",
            "REVOKED",
            "FORBIDDEN",
            "FOLLOWUP_DISABLED",
            "CONVERSATION_BUSY",
            "NOTHING_TO_COMPRESS",
            "SUMMARY_TOO_LONG",
            "MODEL_AUTHENTICATION",
            "MODEL_BALANCE",
            "MODEL_RATE_LIMIT",
            "MODEL_PROVIDER_INTERRUPTED",
            "MODEL_INSUFFICIENT_RESOURCES",
            "MODEL_TIMEOUT",
            "MODEL_INCOMPLETE",
            "MODEL_FILTERED",
            "MODEL_NETWORK",
            "MODEL_PROVIDER",
            "MODEL_INVALID_RESPONSE",
            "UNKNOWN_OPERATION",
            "REQUEST_EXPIRED",
            "RECEIPT_LIMIT",
            "CONFLICT",
            "INVALID_REQUEST",
        )
        for (action in CompanionAction.entries) {
            val fallback = companionFailureMessage(null, action)
            assertTrue(fallback.isNotBlank())
            for (code in codes) {
                val mapped = companionFailureMessage(code, action)
                assertTrue("$action / $code should not be blank", mapped.isNotBlank())
                assertTrue("$action / $code should differ from generic fallback", mapped != fallback)
            }
        }
        assertEquals("Did not receive a complete reply. Host conversation has been synced.", companionFailureMessage(null, CompanionAction.SEND))
        assertEquals("Summary was not saved. Latest host state synced; review and retry.", companionFailureMessage(null, CompanionAction.UPDATE_SUMMARY))
        assertEquals("No compression result received. Latest host state synced; check before retrying.", companionFailureMessage(null, CompanionAction.COMPRESS))
        assertEquals("No save confirmation received. Tap Retry Save to verify without duplicating.", companionFailureMessage(null, CompanionAction.SAVE_MEMORY))
        assertEquals("Unable to read this conversation. Ensure the host is online and unlocked, then tap Refresh.", companionFailureMessage(null, CompanionAction.READ))
    }

    @Test
    fun compressionReconnectDetectsCommittedState() {
        assertTrue(
            compressionCommittedDuringReconnect(
                beforeRevision = 4L,
                beforeRecentCount = 2,
                after = Dialogue(6L, emptyList(), true, "Merged summary"),
            ),
        )
        assertFalse(
            compressionCommittedDuringReconnect(
                beforeRevision = 4L,
                beforeRecentCount = 0,
                after = Dialogue(6L, emptyList(), true, "Merged summary"),
            ),
        )
        assertFalse(
            compressionCommittedDuringReconnect(
                beforeRevision = 4L,
                beforeRecentCount = 2,
                after = Dialogue(5L, emptyList(), true, "Merged summary"),
            ),
        )
        assertFalse(
            compressionCommittedDuringReconnect(
                beforeRevision = 4L,
                beforeRecentCount = 2,
                after = Dialogue(6L, listOf(Exchange("1", "q", "a")), true, "Merged summary"),
            ),
        )
        assertFalse(
            compressionCommittedDuringReconnect(
                beforeRevision = 4L,
                beforeRecentCount = 2,
                after = Dialogue(6L, emptyList(), true, "   "),
            ),
        )
    }

    @Test
    fun dialogueJsonRoundTripsProviderLabelAndUsageAndRejectsMalformedFields() {
        val full = Dialogue(
            revision = 9L,
            recent = listOf(Exchange("1", "Q", "A")),
            enabled = true,
            summary = "Shared memory",
            providerLabel = "Google AI Studio (gemini-3.8-flash)",
            lastUsage = DialogueUsage(139, 37, 12),
        )
        assertEquals(full, full.toJson().dialogue())
        assertEquals(
            "Usage · Input 139 (12 cached), Output 37 tokens",
            full.lastUsage!!.displayText(),
        )
        assertEquals(
            "Usage · Input 80, Output 15 tokens",
            DialogueUsage(80, 15, null).displayText(),
        )

        val uncached = full.copy(lastUsage = DialogueUsage(80, 15))
        assertEquals(uncached, uncached.toJson().dialogue())

        val legacy = JsonParser.parseString(
            """{"revision":3,"enabled":false,"recent":[{"id":"1","question":"q","answer":"a"}]}""",
        ).asJsonObject.dialogue()
        assertNull(legacy.providerLabel)
        assertNull(legacy.lastUsage)

        val oversizedLabel = "a".repeat(129)
        val badLabel = JsonParser.parseString(
            """{"revision":3,"enabled":true,"recent":[],"provider_label":"   "}""",
        ).asJsonObject.dialogue()
        assertNull(badLabel.providerLabel)
        val tooLongLabel = JsonParser.parseString(
            """{"revision":3,"enabled":true,"recent":[],"provider_label":"$oversizedLabel"}""",
        ).asJsonObject.dialogue()
        assertNull(tooLongLabel.providerLabel)

        val badUsages = listOf(
            """{"revision":1,"enabled":true,"recent":[],"usage":"not-an-object"}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":-1,"output_tokens":5}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10,"output_tokens":-2}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10.5,"output_tokens":5}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":"10","output_tokens":5}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10,"output_tokens":5,"cached_input_tokens":11}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10,"output_tokens":5,"cached_input_tokens":-1}}""",
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10,"output_tokens":5,"cached_input_tokens":"2"}}""",
        )
        for (raw in badUsages) {
            assertNull("Expected malformed usage to yield null: $raw", JsonParser.parseString(raw).asJsonObject.dialogue().lastUsage)
        }

        val nullCached = JsonParser.parseString(
            """{"revision":1,"enabled":true,"recent":[],"usage":{"input_tokens":10,"output_tokens":5,"cached_input_tokens":null}}""",
        ).asJsonObject.dialogue()
        assertEquals(DialogueUsage(10, 5, null), nullCached.lastUsage)
    }

    @Test
    fun noteValidationEnforcesUtf8ByteLimitNonBlankAndSurrogateSafety() {
        assertFalse(validCompanionNote(""))
        assertFalse(validCompanionNote("   \n\t "))
        assertFalse(companionNoteTooLong("   "))

        val exactChinese = "\u6d4b".repeat(1365) + "a"
        assertFalse(companionNoteTooLong("  $exactChinese  "))
        assertTrue(validCompanionNote("  $exactChinese  "))

        val overChinese = "\u6d4b".repeat(1366)
        assertTrue(companionNoteTooLong(overChinese))
        assertFalse(validCompanionNote(overChinese))

        val overAscii = "a".repeat(MAX_COMPANION_NOTE_BYTES + 1)
        assertTrue(companionNoteTooLong(overAscii))
        assertFalse(validCompanionNote(overAscii))

        assertFalse(validCompanionNote("\uD800"))
    }

    @Test
    fun clientSpeechPrimitivesAndStateTrackActiveAndChunks() {
        assertEquals(CompanionSpeechState(), CompanionSpeechState(null, CompanionSpeechPhase.IDLE, "", false))
        assertFalse(CompanionSpeechState().active)
        assertFalse(CompanionSpeechState(turnId = null, phase = CompanionSpeechPhase.READING).active)
        assertFalse(CompanionSpeechState(turnId = "t1", phase = CompanionSpeechPhase.IDLE).active)
        assertTrue(CompanionSpeechState(turnId = "t1", phase = CompanionSpeechPhase.PREPARING).active)
        assertTrue(CompanionSpeechState(turnId = "t1", phase = CompanionSpeechPhase.READING).active)

        val chunks = speechChunks("Price is $12.50. Need a lamp!", limit = 20)
        assertEquals(listOf("Price is $12.50. ", "Need a lamp!"), chunks)

        var generation = 1L
        val queued = mutableListOf<Triple<String, Boolean, String>>()
        val statuses = mutableListOf<String>()
        val runner = SpeechQueueRunner(
            request = 1L,
            currentGeneration = { generation },
            enqueue = { chunk, flush, id ->
                queued += Triple(chunk, flush, id)
                true
            },
            onStatus = { reading, finished, failed ->
                statuses += when {
                    failed -> "failed"
                    finished -> "finished"
                    reading -> "reading"
                    else -> "idle"
                }
            },
        )
        assertEquals(chunks, runner.submit("Price is $12.50. Need a lamp!", 20))
        assertEquals(
            listOf(
                Triple("Price is $12.50. ", true, "1-0"),
                Triple("Need a lamp!", false, "1-1"),
            ),
            queued,
        )
        runner.onStart()
        runner.onDone("1-0")
        generation = 2L
        runner.onDone("1-1")
        assertEquals(listOf("reading"), statuses)
    }

    @Test
    fun modelSwitchedNoticeEmitsOnlyWhenProviderChangesBetweenConfiguredModels() {
        assertNull(modelSwitchedNotice(null, "Google AI Studio (gemini-3.8-flash)"))
        assertNull(modelSwitchedNotice("   ", "Google AI Studio (gemini-3.8-flash)"))
        assertNull(modelSwitchedNotice("DeepSeek (deepseek-flash)", null))
        assertNull(modelSwitchedNotice("DeepSeek (deepseek-flash)", "  "))
        assertNull(modelSwitchedNotice("DeepSeek (deepseek-flash)", "DeepSeek (deepseek-flash)"))
        assertEquals(
            "Switched to Google AI Studio (gemini-3.8-flash). Continuing the same conversation with all memories preserved.",
            modelSwitchedNotice("DeepSeek (deepseek-flash)", "Google AI Studio (gemini-3.8-flash)"),
        )
    }

    @Test
    fun exchangeJsonRoundTripsOptionalTimestampAndRejectsInvalidValues() {
        val withAt = Dialogue(
            revision = 3L,
            recent = listOf(Exchange("t1", "Good morning", "Morning!", at = 1_764_030_600_000L)),
            enabled = true,
        )
        assertEquals(withAt, withAt.toJson().dialogue())

        val raw = JsonParser.parseString(
            """
            {
              "revision": 4,
              "enabled": true,
              "recent": [
                {"id": "1", "question": "a", "answer": "b"},
                {"id": "2", "question": "c", "answer": "d", "at": null},
                {"id": "3", "question": "e", "answer": "f", "at": -5},
                {"id": "4", "question": "g", "answer": "h", "at": 12.5},
                {"id": "5", "question": "i", "answer": "j", "at": 0}
              ]
            }
            """.trimIndent(),
        ).asJsonObject.dialogue()
        assertEquals(null, raw.recent[0].at)
        assertEquals(null, raw.recent[1].at)
        assertEquals(null, raw.recent[2].at)
        assertEquals(null, raw.recent[3].at)
        assertEquals(0L, raw.recent[4].at)
    }

    @Test
    fun profileParserAndTimeFormattingPreserveCanonicalAndLegacyFormats() {
        val empty = parseCompanionProfile("   ")
        assertTrue(empty.structured)
        assertTrue(empty.isEmpty())
        assertEquals("", empty.toMarkdown())

        val legacy = parseCompanionProfile("Originally set for Friday, moved to next Monday.")
        assertFalse(legacy.structured)
        assertEquals("Originally set for Friday, moved to next Monday.", legacy.toMarkdown())

        val structuredInput = """
            ## About You
            Prefers unsweetened Americano and quiet window seats.

            ## Rapport
            Call me Alex; keep replies concise and direct.

            ## Shared Episodes & Emotions
            Nov 24 evening walk to unwind.

            ## Current Commitments
            2026-11-30 morning reply to Jordan's email.

            ## Custom Notes
            Buy coffee beans this weekend.
        """.trimIndent()
        val parsed = parseCompanionProfile(structuredInput)
        assertTrue(parsed.structured)
        assertEquals("Prefers unsweetened Americano and quiet window seats.", parsed.aboutYou)
        assertEquals("Call me Alex; keep replies concise and direct.", parsed.rapport)
        assertEquals("Nov 24 evening walk to unwind.", parsed.experiences)
        assertEquals("2026-11-30 morning reply to Jordan's email.", parsed.commitments)
        assertEquals("## Custom Notes\nBuy coffee beans this weekend.", parsed.extra)
        assertEquals(structuredInput, parsed.toMarkdown())

        val partial = parseCompanionProfile("## About You\nEarly to bed, early to rise").copy(commitments = "Buy bulbs before Friday")
        assertEquals("## About You\nEarly to bed, early to rise\n\n## Current Commitments\nBuy bulbs before Friday", partial.toMarkdown())

        // Backward-compatibility: legacy Chinese archive headings still parse cleanly into canonical buckets.
        val legacyChineseInput = """
            ## 关于你
            喜欢无糖美式，偏爱靠窗安静座位。

            ## 相处默契
            叫我小宇，回答简明直接。

            ## 重要经历与情绪
            11 月 24 日散步放松。

            ## 当前约定与未决事项
            2026-11-30 上午回复青梧邮件。
        """.trimIndent()
        val parsedLegacy = parseCompanionProfile(legacyChineseInput)
        assertTrue(parsedLegacy.structured)
        assertEquals("喜欢无糖美式，偏爱靠窗安静座位。", parsedLegacy.aboutYou)
        assertEquals("叫我小宇，回答简明直接。", parsedLegacy.rapport)
        assertEquals("11 月 24 日散步放松。", parsedLegacy.experiences)
        assertEquals("2026-11-30 上午回复青梧邮件。", parsedLegacy.commitments)
        assertTrue(parsedLegacy.toMarkdown().contains("## About You"))
        assertTrue(parsedLegacy.toMarkdown().contains("## Current Commitments"))

        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val now = java.time.ZonedDateTime.of(2026, 11, 25, 15, 20, 0, 0, zone).toInstant().toEpochMilli()
        val sameDay = java.time.ZonedDateTime.of(2026, 11, 25, 8, 5, 0, 0, zone).toInstant().toEpochMilli()
        val yesterday = java.time.ZonedDateTime.of(2026, 11, 24, 21, 30, 0, 0, zone).toInstant().toEpochMilli()
        val sameYear = java.time.ZonedDateTime.of(2026, 10, 3, 9, 15, 0, 0, zone).toInstant().toEpochMilli()
        val lastYear = java.time.ZonedDateTime.of(2025, 12, 31, 23, 59, 0, 0, zone).toInstant().toEpochMilli()

        assertNull(formatExchangeTime(null, now, zone))
        assertNull(formatExchangeTime(-1L, now, zone))
        assertEquals("Today 08:05", formatExchangeTime(sameDay, now, zone))
        assertEquals("Yesterday 21:30", formatExchangeTime(yesterday, now, zone))
        assertEquals("10-03 09:15", formatExchangeTime(sameYear, now, zone))
        assertEquals("2025-12-31 23:59", formatExchangeTime(lastYear, now, zone))

        assertEquals(11, companionRecentBytes(listOf(Exchange("1", "Hello", "World!"))))
        assertEquals("512 B", formatKiB(512))
        assertEquals("1.5 KiB", formatKiB(1536))
    }

    @Test
    fun referenceMetadataValidationAndFailureMessages() {
        val supported = Dialogue(
            revision = 3L,
            recent = emptyList(),
            enabled = true,
            summary = "",
            supportsReferences = true,
        )
        assertTrue(supported.toJson().get("supports_references").asBoolean)
        assertEquals(supported, supported.toJson().dialogue())

        val legacyJson = JsonParser.parseString(
            """{"revision":1,"enabled":true,"summary":"","recent":[]}""",
        ).asJsonObject.dialogue()
        assertFalse(legacyJson.supportsReferences)

        val d1 = CompanionReferenceDetail("id-1", 1, "Downlight $25 each", "device")
        val d2 = CompanionReferenceDetail("id-2", 2, "Ceiling lamp budget $800", "client")
        val d3 = CompanionReferenceDetail("id-3", 1, "Entry sensor light $90", "device")
        val d4 = CompanionReferenceDetail("id-4", 1, "Balcony light $120", "device")
        assertTrue(validCompanionReferences(emptyList()))
        assertTrue(validCompanionReferences(listOf(d1, d2, d3)))
        assertFalse(validCompanionReferences(listOf(d1, d2, d3, d4)))
        assertFalse(validCompanionReferences(listOf(d1, d1.copy(revision = 2))))
        assertFalse(validCompanionReferences(listOf(d1.copy(revision = 0))))
        assertFalse(validCompanionReferences(listOf(d1.copy(content = "   "))))

        val large = CompanionReferenceDetail("id-big", 1, "a".repeat(MAX_COMPANION_REFERENCE_BYTES + 1), "device")
        assertFalse(validCompanionReferences(listOf(large)))
        assertEquals(MAX_COMPANION_REFERENCE_BYTES + 1, companionReferenceBytes(listOf(large)))

        assertTrue(companionFailureMessage("REFERENCE_STALE", CompanionAction.SEND).contains("modified or deleted"))
        assertTrue(companionFailureMessage("REFERENCE_TOO_LARGE", CompanionAction.SEND).contains("6,144"))
    }

    @Test
    fun dueReviewCountAndRetryAfterFormattingAndProtocolEnvelopeParse() {
        val withDue = Dialogue(
            revision = 4L,
            recent = emptyList(),
            enabled = true,
            dueReviewCount = 3,
        )
        val json = withDue.toJson()
        assertEquals(3, json.get("due_review_count").asInt)
        assertEquals(withDue, json.dialogue())

        val zeroDue = Dialogue(revision = 1L, recent = emptyList(), enabled = false, dueReviewCount = 0)
        assertFalse(zeroDue.toJson().has("due_review_count"))
        val negativeDue = JsonParser.parseString(
            """{"revision":1,"enabled":true,"summary":"","recent":[],"due_review_count":-2}""",
        ).asJsonObject.dialogue()
        assertEquals(0, negativeDue.dueReviewCount)

        assertEquals("5 s", formatRetryWaitSeconds(5))
        assertEquals("1 min", formatRetryWaitSeconds(60))
        assertEquals("1 min 30 s", formatRetryWaitSeconds(90))
        assertEquals("2 min 5 s", formatRetryWaitSeconds(125))
        assertEquals(
            "Cloud model rate limit reached. Try again in about 45 s.",
            companionFailureMessage("MODEL_RATE_LIMIT", CompanionAction.SEND, 45),
        )
        assertEquals(
            "Cloud model has insufficient capacity right now. Try again in about 2 min.",
            companionFailureMessage("MODEL_INSUFFICIENT_RESOURCES", CompanionAction.COMPRESS, 120),
        )

        val errBytes = """{"protocol_version":1,"request_id":"req-1","ok":false,"error":{"code":"MODEL_RATE_LIMIT","retry_after_seconds":45}}""".encodeToByteArray()
        val parsed = org.junit.Assert.assertThrows(app.rianstudio.norvel.client.ProtocolFailure::class.java) {
            app.rianstudio.norvel.client.envelope(502, errBytes, "req-1")
        }
        assertEquals("MODEL_RATE_LIMIT", parsed.code)
        assertEquals(45, parsed.retryAfterSeconds)

        val badRetryBytes = """{"protocol_version":1,"request_id":"req-2","ok":false,"error":{"code":"MODEL_RATE_LIMIT","retry_after_seconds":0}}""".encodeToByteArray()
        val badParsed = org.junit.Assert.assertThrows(app.rianstudio.norvel.client.ProtocolFailure::class.java) {
            app.rianstudio.norvel.client.envelope(502, badRetryBytes, "req-2")
        }
        assertEquals("INVALID_RESPONSE", badParsed.code)
    }

    @Test
    fun taskCreationValidationDefaultsReminderFormattingAndFailureMessages() {
        assertFalse(validCompanionTaskInstruction(""))
        assertFalse(validCompanionTaskInstruction("   \n\t "))
        assertFalse(companionTaskInstructionTooLong("   "))

        val exactChinese = "\u6d4b".repeat(1365) + "a"
        assertFalse(companionTaskInstructionTooLong("  $exactChinese  "))
        assertTrue(validCompanionTaskInstruction("  $exactChinese  "))

        val overChinese = "\u6d4b".repeat(1366)
        assertTrue(companionTaskInstructionTooLong(overChinese))
        assertFalse(validCompanionTaskInstruction(overChinese))

        val overAscii = "a".repeat(MAX_COMPANION_TASK_INSTRUCTION_BYTES + 1)
        assertTrue(companionTaskInstructionTooLong(overAscii))
        assertFalse(validCompanionTaskInstruction(overAscii))

        assertFalse(validCompanionTaskInstruction("\uD800"))

        assertEquals("", defaultCompanionTaskInstruction("  \n  "))
        assertEquals("Organize: Confirm delivery date email draft", defaultCompanionTaskInstruction("\n  Confirm delivery date   email draft  \nSecond line details"))
        val longLine = "w".repeat(55)
        val defaulted = defaultCompanionTaskInstruction(longLine)
        assertEquals("Organize: " + "w".repeat(48) + "…", defaulted)

        assertEquals(
            "2026-11-25 18:30 (UTC+08:00)",
            formatCompanionReminderAt(1795602600_000L, java.time.ZoneId.of("Asia/Shanghai")),
        )
        assertEquals(
            "2026-11-25 10:30 (UTC+00:00)",
            formatCompanionReminderAt(1795602600_000L, java.time.ZoneOffset.UTC),
        )

        assertTrue(companionFailureMessage("NOT_FOUND", CompanionAction.CREATE_TASK).contains("Source note"))
        assertTrue(companionFailureMessage("CONFLICT", CompanionAction.CREATE_TASK).contains("changed"))
        assertTrue(companionFailureMessage("INVALID_REQUEST", CompanionAction.CREATE_TASK).contains("4,096"))
        assertTrue(companionFailureMessage(null, CompanionAction.CREATE_TASK).contains("same ID"))

        assertTrue(companionFailureMessage("NOT_FOUND", CompanionAction.SET_REMINDER).contains("Tasks"))
        assertTrue(companionFailureMessage("CONFLICT", CompanionAction.SET_REMINDER).contains("Review time"))
        assertTrue(companionFailureMessage("INVALID_REQUEST", CompanionAction.SET_REMINDER).contains("Invalid review time"))
        assertTrue(companionFailureMessage(null, CompanionAction.SET_REMINDER).contains("task was kept"))

        val withTz = Dialogue(
            revision = 4L,
            recent = emptyList(),
            enabled = true,
            supportsReferences = true,
            supportsTimeZone = true,
            supportsImages = true,
        ).toJson().dialogue()
        assertTrue(withTz.supportsTimeZone)
        assertTrue(withTz.supportsImages)

        val withoutTzJson = com.google.gson.JsonParser.parseString(
            """{"revision":1,"enabled":true,"summary":"","recent":[]}""",
        ).asJsonObject.dialogue()
        assertFalse(withoutTzJson.supportsTimeZone)
        assertFalse(withoutTzJson.supportsImages)

        assertTrue(
            companionFailureMessage("MODEL_IMAGE_UNSUPPORTED", CompanionAction.SEND).contains("Google AI Studio"),
        )
        assertTrue(
            companionFailureMessage("IMAGE_TOO_LARGE", CompanionAction.SEND).contains("exceeds the transfer limit"),
        )
    }
}
