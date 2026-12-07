package app.rianstudio.norvel.storage

import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import app.rianstudio.norvel.chat.*
import app.rianstudio.norvel.pairing.AccessError
import app.rianstudio.norvel.pairing.AccessFailure
import app.rianstudio.norvel.pairing.MemoryApi
import app.rianstudio.norvel.pairing.MemoryReply
import app.rianstudio.norvel.pairing.MemorySession
import app.rianstudio.norvel.pairing.Scope
import app.rianstudio.norvel.companion.DialogueUsage
import app.rianstudio.norvel.companion.dialogue

class CompanionDialogueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.noBackupFilesDir, "companion-check-" + UUID.randomUUID())
    private fun store() = DeviceStore(context, dir, dir.name)
    private val owner = AccountTaskOwner("https://example.invalid/", UUID.randomUUID().toString())

    @After fun clean() {
        val keys = DeviceKeys(dir.name)
        keys.keystore.deleteEntry(keys.identityAlias); keys.keystore.deleteEntry(keys.wrappingAlias)
        dir.deleteRecursively()
    }

    @Test fun migrateVersionElevenKeepsIdentityAndNotes() = runBlocking {
        val old = store()
        old.initialize()
        val snapshot = old.save("旧版试用笔记")
        val keys = DeviceKeys(dir.name)
        val key = old.journal.unwrap(checkNotNull(old.journal.read()), keys.wrappingKey(), keys.publicKeyId())
        try {
            encryptedDriver(key).open(old.databaseFile.path).use { db ->
                db.execSQL("DROP TABLE companion_memory")
                db.execSQL("UPDATE room_master_table SET identity_hash='91f00d829bcc41b8de31b1a8fd5e4ae8' WHERE id=42")
                db.execSQL("PRAGMA user_version=11")
            }
        } finally { key.fill(0) }
        assertEquals(snapshot, store().initialize())
        val conversation = CompanionDialogue(store(), owner, null) {}.read()
        assertEquals(0L, conversation.revision)
        assertTrue(conversation.recent.isEmpty())
    }

    @Test fun compressResumeCorrectAndDoNotDuplicate() = runBlocking {
        var calls = 0
        var rejectCompression = true
        val model = CompanionModel("fixture", TextModel { _, messages -> flow {
            calls++
            if (messages.last().content == "更新这份共同经历。") {
                assertTrue(messages.any { it.content == "周五回信" })
                assertTrue(messages.any { it.content == "改到周一" })
                if (rejectCompression) { emit(ModelEvent.Finish(limited = true)); return@flow }
                emit(ModelEvent.Text("用户后来决定周一回信。"))
            } else {
                if (messages.last().content == "什么时候回信") {
                    assertTrue(messages.any { "后来决定周一" in it.content })
                    assertFalse(messages.any { it.content == "周五回信" })
                }
                emit(ModelEvent.Text("收到。"))
            }
            emit(ModelEvent.Finish())
        } }) {}
        store().initialize()
        val legacy = store().save("仅供旧任务使用")
        fun open() = CompanionDialogue(store(), owner, model) {}
        var state = open().read()
        for (question in listOf("周五回信","改到周一","晚饭后散步","今天有点累","带水","走十分钟")) {
            val id = UUID.randomUUID()
            val previous = state.revision
            state = open().send(id, previous, question, null)
            assertEquals(state, open().send(id, previous, question, null))
        }
        assertEquals(6, calls)
        val rev = state.revision
        val error = runCatching { open().send(UUID.randomUUID(), rev, "什么时候回信", null) }.exceptionOrNull()
        assertTrue(error is FollowUpFailure)
        assertEquals(state.recent, open().read().recent)
        assertTrue(runCatching { open().send(UUID.randomUUID(), rev, "旧客户端", null) }.isFailure)
        rejectCompression = false
        state = open().send(UUID.randomUUID(), open().read().revision, "什么时候回信", null)
        assertEquals(2, state.recent.size)
        assertEquals("用户后来决定周一回信。", state.summary)
        assertEquals(state, open().read())
        assertEquals("用户后来决定周一回信。", open().read().summary)
        assertEquals("用户后来决定周一回信。", store().readCompanion(owner) {}.summary)
        assertEquals(legacy.latest, store().initialize().latest)
        assertTrue(runCatching { CompanionDialogue(store(), owner.copy(registration = UUID.randomUUID().toString()), model) {}.read() }.isFailure)
    }

    @Test fun updateSummaryPersistsCorrectionRejectsStaleRevisionAndWorksOffline() = runBlocking {
        store().initialize()
        fun open(engine: CompanionModel?) = CompanionDialogue(store(), owner, engine) {}

        val saved = open(null).updateSummary(0L, "  原定周五，改为下周一回复。  ")
        assertEquals(1L, saved.revision)
        assertFalse(saved.enabled)
        assertEquals("原定周五，改为下周一回复。", saved.summary)
        assertEquals("原定周五，改为下周一回复。", open(null).read().summary)

        assertEquals(saved, open(null).updateSummary(0L, "原定周五，改为下周一回复。"))
        assertEquals(saved, open(null).updateSummary(1L, "原定周五，改为下周一回复。"))

        val stale = runCatching { open(null).updateSummary(0L, "旧版本内容") }.exceptionOrNull()
        assertTrue(stale is FollowUpFailure && stale.code == "CONFLICT")
        assertEquals("原定周五，改为下周一回复。", open(null).read().summary)

        val oversized = runCatching { open(null).updateSummary(1L, "测".repeat(1366)) }.exceptionOrNull()
        assertTrue(oversized is FollowUpFailure && oversized.code == "INVALID_REQUEST")
        assertEquals("原定周五，改为下周一回复。", open(null).read().summary)

        assertTrue(runCatching {
            CompanionDialogue(store(), owner.copy(registration = UUID.randomUUID().toString()), null) {}
                .updateSummary(1L, "越权")
        }.isFailure)

        val model = CompanionModel("fixture", TextModel { _, messages ->
            flow {
                assertTrue(messages.any { "原定周五，改为下周一回复。" in it.content })
                emit(ModelEvent.Text("已按更正后的下周一记着。"))
                emit(ModelEvent.Finish())
            }
        }) {}
        val next = open(model).send(UUID.randomUUID(), saved.revision, "最终什么时候回信？", null)
        assertEquals("已按更正后的下周一记着。", next.recent.last().answer)
        assertEquals("原定周五，改为下周一回复。", next.summary)

        val cleared = open(null).updateSummary(next.revision, "   ")
        assertEquals(next.revision + 1, cleared.revision)
        assertEquals("", cleared.summary)
        assertEquals("", open(null).read().summary)
    }

    @Test fun compressOnDemandMergesSummaryAndRejectsInvalidStates() = runBlocking {
        store().initialize()
        fun open(engine: CompanionModel?) = CompanionDialogue(store(), owner, engine) {}

        var modelCalls = 0
        var mode = "normal"
        val model = CompanionModel("fixture", TextModel { _, messages ->
            flow {
                modelCalls++
                when (mode) {
                    "oversized" -> {
                        emit(ModelEvent.Text("测".repeat(1366)))
                        emit(ModelEvent.Finish())
                    }
                    "incomplete" -> {
                        emit(ModelEvent.Text("未完成"))
                        emit(ModelEvent.Finish(limited = true))
                    }
                    else -> {
                        if (messages.last().content == "更新这份共同经历。") {
                            assertTrue(messages.any { "已有早间安排。" in it.content })
                            assertTrue(messages.any { it.content == "周五回信给青梧客户" })
                            assertTrue(messages.any { it.content == "改到下周一再回" })
                            emit(ModelEvent.Text("  早间安排已更新：改到下周一回复青梧客户。  "))
                        } else {
                            if (messages.last().content == "最后定哪天？") {
                                assertTrue(messages.any { "早间安排已更新：改到下周一回复青梧客户。" in it.content })
                                assertFalse(messages.any { it.content == "周五回信给青梧客户" })
                            }
                            emit(ModelEvent.Text("记得，已经改到下周一。"))
                        }
                        emit(ModelEvent.Finish())
                    }
                }
            }
        }) {}

        val disabledErr = runCatching { open(null).compress(0L) }.exceptionOrNull()
        assertTrue(disabledErr is FollowUpFailure && disabledErr.code == "FOLLOWUP_DISABLED")
        assertEquals(0, modelCalls)

        val emptyErr = runCatching { open(model).compress(0L) }.exceptionOrNull()
        assertTrue(emptyErr is FollowUpFailure && emptyErr.code == "NOTHING_TO_COMPRESS")
        assertEquals(0, modelCalls)

        var state = open(null).updateSummary(0L, "已有早间安排。")
        state = open(model).send(UUID.randomUUID(), state.revision, "周五回信给青梧客户", null)
        state = open(model).send(UUID.randomUUID(), state.revision, "改到下周一再回", null)
        val callsBeforeCompress = modelCalls

        val staleErr = runCatching { open(model).compress(state.revision - 1) }.exceptionOrNull()
        assertTrue(staleErr is FollowUpFailure && staleErr.code == "CONFLICT")
        assertEquals(callsBeforeCompress, modelCalls)

        val merged = open(model).compress(state.revision)
        assertEquals(state.revision + 2, merged.revision)
        assertTrue(merged.recent.isEmpty())
        assertEquals("早间安排已更新：改到下周一回复青梧客户。", merged.summary)
        assertEquals(merged, open(model).read())

        mode = "oversized"
        val sendBeforeOversized = open(model).send(UUID.randomUUID(), merged.revision, "晚上散步", null)
        val oversizedErr = runCatching { open(model).compress(sendBeforeOversized.revision) }.exceptionOrNull()
        assertTrue(oversizedErr is FollowUpFailure && oversizedErr.code == "SUMMARY_TOO_LONG")
        val afterOversized = open(model).read()
        assertEquals(sendBeforeOversized.revision + 1, afterOversized.revision)
        assertEquals("早间安排已更新：改到下周一回复青梧客户。", afterOversized.summary)
        assertEquals(1, afterOversized.recent.size)

        mode = "incomplete"
        val incompleteErr = runCatching { open(model).compress(afterOversized.revision) }.exceptionOrNull()
        assertTrue(incompleteErr is FollowUpFailure && incompleteErr.code == "MODEL_INCOMPLETE")
        val afterIncomplete = open(model).read()
        assertEquals(afterOversized.revision + 1, afterIncomplete.revision)
        assertEquals("早间安排已更新：改到下周一回复青梧客户。", afterIncomplete.summary)
        assertEquals(1, afterIncomplete.recent.size)

        mode = "normal"
        val next = open(model).send(UUID.randomUUID(), afterIncomplete.revision, "最后定哪天？", null)
        assertEquals("记得，已经改到下周一。", next.recent.last().answer)

        val wrongOwner = runCatching {
            CompanionDialogue(store(), owner.copy(registration = UUID.randomUUID().toString()), model) {}
                .compress(next.revision)
        }.exceptionOrNull()
        assertTrue(wrongOwner is MemoryFailure && wrongOwner.issue == MemoryIssue.NOT_FOUND)

        val stored = store().readCompanion(owner) {}
        val prepared = MemoryBackup.prepare(
            BackupSnapshot(
                createdAt = 1_000L,
                records = emptyList(),
                companion = CompanionBackup(stored.revision, stored.summary, parseCompanionTurns(stored.recent)),
            ),
        )
        val restored = MemoryBackup.restore(prepared.encrypted, prepared.recoveryCode)
        assertEquals(stored.revision, restored.companion?.revision)
        assertEquals(stored.summary, restored.companion?.summary)
        assertEquals(parseCompanionTurns(stored.recent), restored.companion?.turns)
    }

    @Test fun memoryApiConversationCompressEnforcesScopesAndOwner() = runBlocking {
        store().initialize()
        val model = CompanionModel("fixture", TextModel { _, _ ->
            flow {
                emit(ModelEvent.Text("API 压缩后的概述。"))
                emit(ModelEvent.Finish())
            }
        }) {}
        var state = CompanionDialogue(store(), owner, model) {}
            .send(UUID.randomUUID(), 0L, "需要压缩的一句话", null)
        val clientId = UUID.randomUUID()

        fun envelope(operation: String, payload: JsonObject): ByteArray = JsonObject().apply {
            addProperty("protocol_version", 1)
            addProperty("request_id", UUID.randomUUID().toString())
            addProperty("operation", operation)
            add("payload", payload)
        }.toString().toByteArray()

        fun sessionWith(scopes: Set<Scope>) = MemorySession(clientId) { scope ->
            if (scope !in scopes) throw AccessFailure(AccessError.FORBIDDEN)
        }

        val fullScopes = setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)
        val noOwnerReply = MemoryApi(store(), null, model).handle(
            envelope("conversation.compress", JsonObject().apply { addProperty("revision", state.revision) }),
            sessionWith(fullScopes),
        )
        assertEquals(403, noOwnerReply.status)
        assertEquals("FORBIDDEN", JsonParser.parseString(noOwnerReply.body.decodeToString()).asJsonObject.getAsJsonObject("error").get("code").asString)

        val readOnlyReply = MemoryApi(store(), owner, model).handle(
            envelope("conversation.compress", JsonObject().apply { addProperty("revision", state.revision) }),
            sessionWith(setOf(Scope.DEVICE_READ, Scope.MEMORY_READ)),
        )
        assertEquals(403, readOnlyReply.status)
        assertEquals("FORBIDDEN", JsonParser.parseString(readOnlyReply.body.decodeToString()).asJsonObject.getAsJsonObject("error").get("code").asString)

        val invalidReply = MemoryApi(store(), owner, model).handle(
            envelope("conversation.compress", JsonObject()),
            sessionWith(fullScopes),
        )
        assertEquals(400, invalidReply.status)
        assertEquals("INVALID_REQUEST", JsonParser.parseString(invalidReply.body.decodeToString()).asJsonObject.getAsJsonObject("error").get("code").asString)

        val okReply = MemoryApi(store(), owner, model).handle(
            envelope("conversation.compress", JsonObject().apply { addProperty("revision", state.revision) }),
            sessionWith(fullScopes),
        )
        assertEquals(200, okReply.status)
        val okJson = JsonParser.parseString(okReply.body.decodeToString()).asJsonObject
        val dialogue = okJson.getAsJsonObject("result").dialogue()
        assertEquals(state.revision + 2, dialogue.revision)
        assertTrue(dialogue.recent.isEmpty())
        assertEquals("API 压缩后的概述。", dialogue.summary)

        val conflictReply = MemoryApi(store(), owner, model).handle(
            envelope("conversation.compress", JsonObject().apply { addProperty("revision", state.revision) }),
            sessionWith(fullScopes),
        )
        assertEquals(409, conflictReply.status)
        assertEquals("CONFLICT", JsonParser.parseString(conflictReply.body.decodeToString()).asJsonObject.getAsJsonObject("error").get("code").asString)
    }

    @Test fun providerLabelAndUsagePropagateThroughSendReplayCompressAndMemoryApi() = runBlocking {
        store().initialize()
        var includeUsage = true
        val model = CompanionModel(
            "fixture",
            TextModel { _, messages ->
                flow {
                    if (messages.last().content == "更新这份共同经历。") {
                        emit(ModelEvent.Text("合并后的共同经历。"))
                        emit(ModelEvent.Finish(usage = if (includeUsage) ModelUsage(200, 40, 20) else null))
                    } else {
                        emit(ModelEvent.Text("好的，先记着。"))
                        emit(ModelEvent.Finish(usage = ModelUsage(50, 10, 5)))
                    }
                }
            },
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        ) {}

        val api = MemoryApi(store(), owner, model)
        val clientId = UUID.randomUUID()
        val fullScopes = setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)
        val session = MemorySession(clientId) { scope ->
            if (scope !in fullScopes) throw AccessFailure(AccessError.FORBIDDEN)
        }
        fun envelope(operation: String, payload: JsonObject, id: UUID = UUID.randomUUID()): ByteArray = JsonObject().apply {
            addProperty("protocol_version", 1)
            addProperty("request_id", id.toString())
            addProperty("operation", operation)
            add("payload", payload)
        }.toString().toByteArray()

        val initial = JsonParser.parseString(api.handle(envelope("conversation.get", JsonObject()), session).body.decodeToString())
            .asJsonObject.getAsJsonObject("result").dialogue()
        assertEquals("Google AI Studio（gemini-3.8-flash）", initial.providerLabel)
        assertNull(initial.lastUsage)

        val turnId = UUID.randomUUID()
        val sendReq = envelope(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", initial.revision)
                addProperty("question", "今天怎么样？")
            },
            id = turnId,
        )
        val sent = JsonParser.parseString(api.handle(sendReq, session).body.decodeToString())
            .asJsonObject.getAsJsonObject("result").dialogue()
        assertEquals("Google AI Studio（gemini-3.8-flash）", sent.providerLabel)
        assertEquals(DialogueUsage(50, 10, 5), sent.lastUsage)

        val replayed = CompanionDialogue(store(), owner, model) {}.send(turnId, initial.revision, "今天怎么样？", null)
        assertEquals("Google AI Studio（gemini-3.8-flash）", replayed.providerLabel)
        assertNull(replayed.lastUsage)

        val compressed = JsonParser.parseString(
            api.handle(envelope("conversation.compress", JsonObject().apply { addProperty("revision", sent.revision) }), session)
                .body.decodeToString(),
        ).asJsonObject.getAsJsonObject("result").dialogue()
        assertEquals("Google AI Studio（gemini-3.8-flash）", compressed.providerLabel)
        assertEquals(DialogueUsage(200, 40, 20), compressed.lastUsage)

        // Trigger automatic history compression (>= 6 turns): combines compress + reply usage when both present.
        var cur = compressed
        repeat(6) { idx ->
            cur = CompanionDialogue(store(), owner, model) {}.send(UUID.randomUUID(), cur.revision, "第 $idx 轮", null)
        }
        val autoCombined = CompanionDialogue(store(), owner, model) {}.send(UUID.randomUUID(), cur.revision, "触发合并", null)
        assertEquals(2, autoCombined.recent.size)
        assertEquals(DialogueUsage(250, 50, 25), autoCombined.lastUsage)

        // If compression omits usage, combined auto-compression usage omits rather than under-reporting.
        includeUsage = false
        cur = autoCombined
        repeat(4) { idx ->
            cur = CompanionDialogue(store(), owner, model) {}.send(UUID.randomUUID(), cur.revision, "再来 $idx", null)
        }
        assertEquals(6, cur.recent.size)
        val autoPartial = CompanionDialogue(store(), owner, model) {}.send(UUID.randomUUID(), cur.revision, "触发缺失统计", null)
        assertEquals(2, autoPartial.recent.size)
        assertNull(autoPartial.lastUsage)
    }

    @Test fun switchingCloudModelsPreservesSingleConversationAndInheritsFullMemory() = runBlocking {
        store().initialize()
        val archiveText = "## 关于你\n用户叫小宇。\n\n## 相处默契\n自然陪伴。\n\n## 重要经历与情绪\n装修忙碌后散步。\n\n## 当前约定与未决事项\n下周一上午回信。"
        val deepSeekModel = CompanionModel(
            "sk-deepseek",
            TextModel { _, messages ->
                flow {
                    if (messages.last().content == "更新这份共同经历。") {
                        val sys = messages.first { it.role == "system" }.content
                        assertTrue(sys.contains("## 关于你"))
                        assertTrue(sys.contains("## 相处默契"))
                        assertTrue(sys.contains("## 重要经历与情绪"))
                        assertTrue(sys.contains("## 当前约定与未决事项"))
                        emit(ModelEvent.Text(archiveText))
                    } else {
                        emit(ModelEvent.Text("好，周五改到下周一再回信。"))
                    }
                    emit(ModelEvent.Finish())
                }
            },
            providerLabel = "DeepSeek（deepseek-flash）",
        ) {}

        var step = CompanionDialogue(store(), owner, deepSeekModel) {}.send(
            UUID.randomUUID(),
            0L,
            "我是小宇，回信改到下周一上午。",
            null,
        )
        step = CompanionDialogue(store(), owner, deepSeekModel) {}.compress(step.revision)
        assertEquals(archiveText, step.summary)
        step = CompanionDialogue(store(), owner, deepSeekModel) {}.send(
            UUID.randomUUID(),
            step.revision,
            "晚饭后一起走十分钟。",
            null,
        )
        assertEquals("DeepSeek（deepseek-flash）", step.providerLabel)

        val capturedGeminiMessages = mutableListOf<ModelMessage>()
        val geminiModel = CompanionModel(
            "gemini-key",
            TextModel { _, messages ->
                capturedGeminiMessages += messages
                flow {
                    emit(ModelEvent.Text("记得你改到了下周一上午，刚才还说晚饭后散步。"))
                    emit(ModelEvent.Finish())
                }
            },
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        ) {}
        deepSeekModel.close()

        val closedError = runCatching {
            CompanionDialogue(store(), owner, deepSeekModel) {}.send(UUID.randomUUID(), step.revision, "旧模型", null)
        }.exceptionOrNull()
        assertTrue(closedError is FollowUpFailure && closedError.code == "FOLLOWUP_DISABLED")

        val reconciled = CompanionDialogue(store(), owner, geminiModel) {}.read()
        assertEquals(step.revision + 1L, reconciled.revision)
        assertEquals(step.recent, reconciled.recent)
        assertEquals(archiveText, reconciled.summary)

        val switched = CompanionDialogue(store(), owner, geminiModel) {}.send(
            UUID.randomUUID(),
            reconciled.revision,
            "我刚才说过晚上干嘛来着？",
            null,
        )
        assertEquals(reconciled.revision + 2L, switched.revision)
        assertEquals("Google AI Studio（gemini-3.8-flash）", switched.providerLabel)
        assertEquals(2, switched.recent.size)
        assertEquals(archiveText, switched.summary)
        assertTrue(capturedGeminiMessages.first { it.role == "system" }.content.contains("不要因切换模型而重新自我介绍"))
        assertTrue(capturedGeminiMessages.any { archiveText in it.content })
        assertTrue(capturedGeminiMessages.any { it.content == "晚饭后一起走十分钟。" })

        val deepSeekAgain = CompanionModel(
            "sk-deepseek-new",
            TextModel { _, messages ->
                flow {
                    assertTrue(messages.any { archiveText in it.content })
                    assertTrue(messages.any { it.content == "晚饭后一起走十分钟。" })
                    assertTrue(messages.any { it.content == "我刚才说过晚上干嘛来着？" })
                    emit(ModelEvent.Text(archiveText + "\n今晚已陪散步。"))
                    emit(ModelEvent.Finish())
                }
            },
            providerLabel = "DeepSeek（deepseek-flash）",
        ) {}
        val compressedBack = CompanionDialogue(store(), owner, deepSeekAgain) {}.compress(switched.revision)
        assertEquals(switched.revision + 2L, compressedBack.revision)
        assertTrue(compressedBack.recent.isEmpty())
        assertTrue(compressedBack.summary.contains("今晚已陪散步。"))
        assertEquals(compressedBack.summary, store().readCompanion(owner) {}.summary)
    }

    @Test fun temporalContextAnchorsRepliesCompressionAndSurvivesModelSwitchAndBackup() = runBlocking {
        store().initialize()
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        var fakeNow = java.time.ZonedDateTime.of(2026, 11, 25, 8, 30, 0, 0, zone).toInstant().toEpochMilli()
        val eveningNow = java.time.ZonedDateTime.of(2026, 11, 25, 20, 10, 0, 0, zone).toInstant().toEpochMilli()

        val turn1Messages = mutableListOf<ModelMessage>()
        val modelA = CompanionModel(
            "sk-deepseek-time",
            TextModel { _, messages ->
                turn1Messages += messages
                flow {
                    emit(ModelEvent.Text("早安，先记下明早要拿快递。"))
                    emit(ModelEvent.Finish())
                }
            },
            providerLabel = "DeepSeek（deepseek-flash）",
        ) {}
        val afterTurn1 = CompanionDialogue(store(), owner, modelA, verify = {}, clock = { fakeNow }, zone = { zone })
            .send(UUID.randomUUID(), 0L, "明早顺便去取快递。", null)
        assertEquals(fakeNow, afterTurn1.recent.single().at)
        assertTrue(afterTurn1.supportsTimeZone)
        assertTrue(turn1Messages.first { it.role == "system" }.content.contains("2026-11-25（周三）早上 08:30（时区 Asia/Shanghai，UTC+08:00）"))

        fakeNow = eveningNow
        val turn2Messages = mutableListOf<ModelMessage>()
        val compressMessages = mutableListOf<ModelMessage>()
        val modelB = CompanionModel(
            "gemini-key-time",
            TextModel { _, messages ->
                if (messages.last().content == "更新这份共同经历。") {
                    compressMessages += messages
                } else {
                    turn2Messages += messages
                }
                flow {
                    emit(
                        ModelEvent.Text(
                            if (messages.last().content == "更新这份共同经历。") {
                                "## 当前约定与未决事项\n2026-11-26（周四）取快递，今早改到了 2026-11-27。"
                            } else {
                                "记住是今天早上 08:30 说起这件事的。"
                            },
                        ),
                    )
                    emit(ModelEvent.Finish())
                }
            },
            providerLabel = "Google AI Studio（gemini-3.8-flash）",
        ) {}
        modelA.close()

        val api = MemoryApi(store(), owner, modelB)
        val session = MemorySession(UUID.randomUUID()) { scope ->
            if (scope !in setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
                throw AccessFailure(AccessError.FORBIDDEN)
            }
        }
        val readViaApi = JsonParser.parseString(
            api.handle(
                JsonObject().apply {
                    addProperty("protocol_version", 1)
                    addProperty("request_id", UUID.randomUUID().toString())
                    addProperty("operation", "conversation.get")
                    add("payload", JsonObject())
                }.toString().encodeToByteArray(),
                session,
            ).body.decodeToString(),
        ).asJsonObject.getAsJsonObject("result").dialogue()
        assertEquals(afterTurn1.recent, readViaApi.recent)
        assertEquals(afterTurn1.recent.single().at, readViaApi.recent.single().at)

        val afterTurn2 = CompanionDialogue(store(), owner, modelB, verify = {}, clock = { fakeNow }, zone = { zone })
            .send(UUID.randomUUID(), afterTurn1.revision, "还是改到周五取吧", null)
        assertEquals(2, afterTurn2.recent.size)
        assertEquals(eveningNow, afterTurn2.recent[1].at)
        assertTrue(turn2Messages.first { it.role == "system" }.content.contains("2026-11-25（周三）晚上 20:10（时区 Asia/Shanghai，UTC+08:00）"))
        assertTrue(turn2Messages.any { "第 1 轮：2026-11-25（周三）早上 08:30" in it.content })
        // Verbatim user/assistant turn texts remain untouched by timestamps.
        assertTrue(turn2Messages.any { it.role == "user" && it.content == "明早顺便去取快递。" })
        assertTrue(turn2Messages.any { it.role == "assistant" && it.content == "早安，先记下明早要拿快递。" })

        val snapshot = store().snapshotForBackup()
        val encrypted = MemoryBackup.prepare(snapshot)
        val restored = MemoryBackup.restore(encrypted.encrypted, encrypted.recoveryCode)
        assertEquals(snapshot.companion, restored.companion)
        assertEquals(listOf(afterTurn1.recent[0].at, eveningNow), restored.companion?.turns?.map { it.at })

        val compressed = CompanionDialogue(store(), owner, modelB, verify = {}, clock = { fakeNow }, zone = { zone })
            .compress(afterTurn2.revision)
        assertTrue(compressMessages.any { "第 1 轮：2026-11-25（周三）早上 08:30" in it.content })
        assertTrue(compressMessages.any { "第 2 轮：2026-11-25（周三）晚上 20:10" in it.content })
        assertTrue(compressed.summary.contains("## 当前约定与未决事项"))

        // MemoryApi accepts client's explicit time_zone override and rejects invalid zone names.
        val apiWithClock = MemoryApi(store(), owner, modelB, clock = { fakeNow })
        turn2Messages.clear()
        val invalidZone = apiWithClock.handle(
            JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", UUID.randomUUID().toString())
                addProperty("operation", "conversation.send")
                add("payload", JsonObject().apply {
                    addProperty("revision", compressed.revision)
                    addProperty("question", "时区校验")
                    addProperty("time_zone", "Mars/Olympus")
                })
            }.toString().encodeToByteArray(),
            session,
        )
        assertEquals(400, invalidZone.status)
        assertTrue(turn2Messages.isEmpty())

        val validLaZone = apiWithClock.handle(
            JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", UUID.randomUUID().toString())
                addProperty("operation", "conversation.send")
                add("payload", JsonObject().apply {
                    addProperty("revision", compressed.revision)
                    addProperty("question", "我现在当地几点？")
                    addProperty("time_zone", "America/Los_Angeles")
                })
            }.toString().encodeToByteArray(),
            session,
        )
        assertEquals(200, validLaZone.status)
        assertTrue(
            turn2Messages.first { it.role == "system" }.content.contains("2026-11-25（周三）凌晨 04:10（时区 America/Los_Angeles，UTC-08:00）"),
        )
    }

    @Test fun explicitNoteReferencesVerifyVersionsIsolateSingleTurnAndRejectStaleOrOversized() = runBlocking {
        store().initialize()
        var noteA = checkNotNull(store().save("note-a-selected：客厅筒灯预算 480 元").latest)
        val noteB = checkNotNull(store().save("note-b-unselected：卫生间防水备忘").latest)
        val largeC = checkNotNull(store().save("c".repeat(3_500)).latest)
        val largeD = checkNotNull(store().save("d".repeat(3_500)).latest)

        val calls = mutableListOf<List<ModelMessage>>()
        val model = CompanionModel("sk-ref-test", TextModel { _, messages ->
            calls += messages
            flow {
                emit(
                    ModelEvent.Text(
                        if (messages.last().content == "更新这份共同经历。") {
                            "## 当前约定与未决事项\n已完成对话归档。"
                        } else {
                            "好的，已结合本轮参考笔记答复。"
                        },
                    ),
                )
                emit(ModelEvent.Finish())
            }
        }) {}

        val api = MemoryApi(store(), owner, model)
        val session = MemorySession(UUID.randomUUID()) { scope ->
            if (scope !in setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
                throw AccessFailure(AccessError.FORBIDDEN)
            }
        }
        suspend fun apiRequest(operation: String, payload: JsonObject): Pair<Int, JsonObject> {
            val env = JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", UUID.randomUUID().toString())
                addProperty("operation", operation)
                add("payload", payload)
            }.toString().encodeToByteArray()
            val reply = api.handle(env, session)
            return reply.status to JsonParser.parseString(reply.body.decodeToString()).asJsonObject
        }

        val (getStatus, getBody) = apiRequest("conversation.get", JsonObject())
        assertEquals(200, getStatus)
        val initial = getBody.getAsJsonObject("result").dialogue()
        assertTrue(initial.supportsReferences)

        // 1. Send with explicit noteA reference.
        val (s1Status, s1Body) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", initial.revision)
                addProperty("question", "帮我看下客厅预算")
                add(
                    "sources",
                    com.google.gson.JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("memory_id", noteA.memoryId)
                            addProperty("revision", noteA.revision)
                        })
                    },
                )
            },
        )
        assertEquals(200, s1Status)
        val afterS1 = s1Body.getAsJsonObject("result").dialogue()
        assertEquals(1, calls.size)
        assertTrue(calls[0].any { "note-a-selected：客厅筒灯预算 480 元" in it.content })
        assertFalse(calls[0].any { noteB.content in it.content || noteA.memoryId in it.content || noteA.sourceId in it.content })
        assertFalse(store().readCompanion(owner) {}.recent.contains("note-a-selected"))

        // 2. Subsequent turn without sources must NOT receive noteA.
        val (s2Status, s2Body) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", afterS1.revision)
                addProperty("question", "今晚早点休息")
            },
        )
        assertEquals(200, s2Status)
        val afterS2 = s2Body.getAsJsonObject("result").dialogue()
        assertEquals(2, calls.size)
        assertFalse(calls[1].any { "note-a-selected" in it.content })

        // 3. Stale revision after note correction is rejected BEFORE reservation or model call.
        val updatedNoteA = store().correctMemory(noteA.memoryId, noteA.revision, "note-a-corrected：客厅筒灯预算 620 元")
        assertEquals(2, updatedNoteA.revision)
        val (staleStatus, staleBody) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", afterS2.revision)
                addProperty("question", "再算一遍")
                add(
                    "sources",
                    com.google.gson.JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("memory_id", noteA.memoryId)
                            addProperty("revision", noteA.revision)
                        })
                    },
                )
            },
        )
        assertEquals(409, staleStatus)
        assertEquals("REFERENCE_STALE", staleBody.getAsJsonObject("error").get("code").asString)
        assertEquals(2, calls.size)
        assertEquals(afterS2.revision, store().readCompanion(owner) {}.revision)

        // 4. Deleted note is rejected with REFERENCE_STALE.
        val delClient = UUID.randomUUID()
        val ticket = store().prepareMutation(delClient, MutationKind.DELETE) {}
        store().mutateMemory(delClient, UUID.fromString(ticket.requestId), MemoryMutation.Delete(UUID.fromString(noteB.memoryId))) {}
        val (delStatus, delBody) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", afterS2.revision)
                addProperty("question", "看卫生间备忘")
                add(
                    "sources",
                    com.google.gson.JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("memory_id", noteB.memoryId)
                            addProperty("revision", noteB.revision)
                        })
                    },
                )
            },
        )
        assertEquals(409, delStatus)
        assertEquals("REFERENCE_STALE", delBody.getAsJsonObject("error").get("code").asString)
        assertEquals(2, calls.size)

        // 5. Total bytes > 6,144 fails with 400 REFERENCE_TOO_LARGE; > 3 or duplicates fail with INVALID_REQUEST.
        val (bigStatus, bigBody) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", afterS2.revision)
                addProperty("question", "带超长笔记")
                add(
                    "sources",
                    com.google.gson.JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("memory_id", largeC.memoryId)
                            addProperty("revision", largeC.revision)
                        })
                        add(JsonObject().apply {
                            addProperty("memory_id", largeD.memoryId)
                            addProperty("revision", largeD.revision)
                        })
                    },
                )
            },
        )
        assertEquals(400, bigStatus)
        assertEquals("REFERENCE_TOO_LARGE", bigBody.getAsJsonObject("error").get("code").asString)

        val (dupStatus, dupBody) = apiRequest(
            "conversation.send",
            JsonObject().apply {
                addProperty("revision", afterS2.revision)
                addProperty("question", "重复笔记")
                add(
                    "sources",
                    com.google.gson.JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("memory_id", updatedNoteA.memoryId)
                            addProperty("revision", updatedNoteA.revision)
                        })
                        add(JsonObject().apply {
                            addProperty("memory_id", updatedNoteA.memoryId)
                            addProperty("revision", updatedNoteA.revision)
                        })
                    },
                )
            },
        )
        assertEquals(400, dupStatus)
        assertEquals("INVALID_REQUEST", dupBody.getAsJsonObject("error").get("code").asString)
        assertEquals(2, calls.size)

        // 6. Compress never includes previously referenced noteA.
        val (compStatus, _) = apiRequest(
            "conversation.compress",
            JsonObject().apply { addProperty("revision", afterS2.revision) },
        )
        assertEquals(200, compStatus)
        assertEquals(3, calls.size)
        assertFalse(calls[2].any { "note-a-selected" in it.content })
    }

    @Test fun dueReviewCountAndRetryAfterPropagateThroughDialogueAndMemoryApi() = runBlocking {
        var fakeNow = 1_000_000L
        val clockedStore = DeviceStore(context, dir, dir.name, clock = { fakeNow })
        clockedStore.initialize()
        val note = checkNotNull(clockedStore.save("交期核对备忘").latest)
        val otherOwner = AccountTaskOwner("https://example.invalid/", UUID.randomUUID().toString())

        val dueTask = clockedStore.createAccountTask(
            owner,
            UUID.randomUUID(),
            "提醒核对交期邮件",
            listOf(SelectedVersion(note.memoryId, note.revision)),
        ) {}
        val dueToken = UUID.randomUUID()
        val savedDue = clockedStore.changeAccountReminder(
            owner,
            UUID.fromString(dueTask.taskId),
            dueTask.instructionRevision,
            dueToken,
            1_060_000L,
            null,
        ) {}

        val futureTask = clockedStore.createAccountTask(
            owner,
            UUID.randomUUID(),
            "下周计划",
            listOf(SelectedVersion(note.memoryId, note.revision)),
        ) {}
        clockedStore.changeAccountReminder(
            owner,
            UUID.fromString(futureTask.taskId),
            futureTask.instructionRevision,
            UUID.randomUUID(),
            5_000_000L,
            null,
        ) {}

        val otherTask = clockedStore.createAccountTask(
            otherOwner,
            UUID.randomUUID(),
            "其他账号任务",
            listOf(SelectedVersion(note.memoryId, note.revision)),
        ) {}
        clockedStore.changeAccountReminder(
            otherOwner,
            UUID.fromString(otherTask.taskId),
            otherTask.instructionRevision,
            UUID.randomUUID(),
            1_060_000L,
            null,
        ) {}

        fakeNow = 1_100_000L

        var failRateLimit = false
        val captured = mutableListOf<ModelMessage>()
        val model = CompanionModel("sk-due-test", TextModel { _, messages ->
            captured += messages
            if (failRateLimit) throw ChatFailure(ChatIssue.RATE_LIMIT, retryAfterSeconds = 45)
            flow {
                emit(ModelEvent.Text("收到，我在呢。"))
                emit(ModelEvent.Finish())
            }
        }) {}

        val session = MemorySession(UUID.randomUUID()) { scope ->
            if (scope !in setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
                throw AccessFailure(AccessError.FORBIDDEN)
            }
        }
        val api = MemoryApi(clockedStore, owner, model, clock = { fakeNow })
        val dialogue = CompanionDialogue(
            clockedStore,
            owner,
            model,
            verify = {},
            clock = { fakeNow },
            zone = { java.time.ZoneId.of("Asia/Shanghai") },
        )
        assertEquals(1, dialogue.read().dueReviewCount)

        val getReply = api.handle(
            JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", UUID.randomUUID().toString())
                addProperty("operation", "conversation.get")
                add("payload", JsonObject())
            }.toString().encodeToByteArray(),
            session,
        )
        assertEquals(200, getReply.status)
        val parsedGet = JsonParser.parseString(getReply.body.decodeToString()).asJsonObject.getAsJsonObject("result").dialogue()
        assertEquals(1, parsedGet.dueReviewCount)

        // Normal dialogue reply never receives reminder/task text.
        val replyOk = dialogue.send(UUID.randomUUID(), parsedGet.revision, "下午好", null)
        assertEquals(1, replyOk.dueReviewCount)
        assertFalse(captured.any { "提醒核对交期邮件" in it.content || "下周计划" in it.content })

        // Rate limit Retry-After propagates in MemoryApi error JSON.
        failRateLimit = true
        val limitedReply = api.handle(
            JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", UUID.randomUUID().toString())
                addProperty("operation", "conversation.send")
                add("payload", JsonObject().apply {
                    addProperty("revision", replyOk.revision)
                    addProperty("question", "再问一句")
                })
            }.toString().encodeToByteArray(),
            session,
        )
        assertEquals(502, limitedReply.status)
        val errObj = JsonParser.parseString(limitedReply.body.decodeToString()).asJsonObject.getAsJsonObject("error")
        assertEquals("MODEL_RATE_LIMIT", errObj.get("code").asString)
        assertEquals(45, errObj.get("retry_after_seconds").asInt)

        // Closing the due reminder resets count back to 0.
        clockedStore.changeAccountReminder(
            owner,
            UUID.fromString(dueTask.taskId),
            dueTask.instructionRevision,
            UUID.fromString(savedDue.token),
            null,
            null,
        ) {}
        assertEquals(0, dialogue.read().dueReviewCount)
    }

    @Test fun createTaskAndReminderFromSavedNoteIsIdempotentAndUpdatesDueReviewCount() = runBlocking {
        var fakeNow = 2_000_000L
        val clockedStore = DeviceStore(context, dir, dir.name, clock = { fakeNow })
        clockedStore.initialize()
        val savedNote = checkNotNull(clockedStore.save("周五前核对青梧客户交期并回复").latest)
        val model = CompanionModel("sk-task-bridge", TextModel { _, _ ->
            flow {
                emit(ModelEvent.Text("已收到。"))
                emit(ModelEvent.Finish())
            }
        }) {}
        val session = MemorySession(UUID.randomUUID()) { scope ->
            if (scope !in setOf(Scope.DEVICE_READ, Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
                throw AccessFailure(AccessError.FORBIDDEN)
            }
        }
        val api = MemoryApi(clockedStore, owner, model, clock = { fakeNow })
        val taskId = UUID.randomUUID()
        val sources = com.google.gson.JsonArray().apply {
            add(JsonObject().apply {
                addProperty("memory_id", savedNote.memoryId)
                addProperty("revision", savedNote.revision)
            })
        }

        suspend fun callApi(op: String, payload: JsonObject, reqId: UUID = UUID.randomUUID()): MemoryReply = api.handle(
            JsonObject().apply {
                addProperty("protocol_version", 1)
                addProperty("request_id", reqId.toString())
                addProperty("operation", op)
                add("payload", payload)
            }.toString().encodeToByteArray(),
            session,
        )

        val createPayload = JsonObject().apply {
            addProperty("task_id", taskId.toString())
            addProperty("instruction", "整理：周五前核对青梧客户交期并回复")
            add("sources", sources)
        }
        val firstCreate = callApi("task.create", createPayload)
        assertEquals(200, firstCreate.status)
        val createdJson = JsonParser.parseString(firstCreate.body.decodeToString()).asJsonObject.getAsJsonObject("result")
        assertEquals(taskId.toString(), createdJson.get("task_id").asString)
        val rev = createdJson.get("instruction_revision").asInt

        // Idempotent replay with same task_id and payload succeeds.
        val replayCreate = callApi("task.create", createPayload)
        assertEquals(200, replayCreate.status)

        // Conflicting instruction on same task_id is rejected.
        val conflictCreate = callApi(
            "task.create",
            JsonObject().apply {
                addProperty("task_id", taskId.toString())
                addProperty("instruction", "改写另一个要求")
                add("sources", sources)
            },
        )
        assertEquals(409, conflictCreate.status)
        assertEquals(
            "CONFLICT",
            JsonParser.parseString(conflictCreate.body.decodeToString()).asJsonObject.getAsJsonObject("error").get("code").asString,
        )

        // Stale source note revision is rejected.
        val staleSourceCreate = callApi(
            "task.create",
            JsonObject().apply {
                addProperty("task_id", UUID.randomUUID().toString())
                addProperty("instruction", "整理：过期来源")
                add("sources", com.google.gson.JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("memory_id", savedNote.memoryId)
                        addProperty("revision", savedNote.revision + 1)
                    })
                })
            },
        )
        assertEquals(409, staleSourceCreate.status)

        // Setting a future reminder via task.reminder.set is idempotent and updates due_review_count when due.
        val reminderToken = UUID.randomUUID()
        val dueAt = fakeNow + 60_000L
        val setReminderPayload = JsonObject().apply {
            addProperty("task_id", taskId.toString())
            addProperty("expected_revision", rev)
            addProperty("due_at", dueAt)
        }
        val firstReminder = callApi("task.reminder.set", setReminderPayload, reminderToken)
        assertEquals(200, firstReminder.status)
        val reminderJson = JsonParser.parseString(firstReminder.body.decodeToString()).asJsonObject.getAsJsonObject("result")
        assertEquals(reminderToken.toString(), reminderJson.get("reminder_id").asString)
        assertEquals(dueAt, reminderJson.get("due_at").asLong)

        val replayReminder = callApi("task.reminder.set", setReminderPayload, reminderToken)
        assertEquals(200, replayReminder.status)

        val getBeforeDue = callApi("conversation.get", JsonObject())
        assertEquals(200, getBeforeDue.status)
        assertEquals(
            0,
            JsonParser.parseString(getBeforeDue.body.decodeToString()).asJsonObject.getAsJsonObject("result").dialogue().dueReviewCount,
        )

        fakeNow = dueAt + 1_000L
        val getAfterDue = callApi("conversation.get", JsonObject())
        assertEquals(200, getAfterDue.status)
        assertEquals(
            1,
            JsonParser.parseString(getAfterDue.body.decodeToString()).asJsonObject.getAsJsonObject("result").dialogue().dueReviewCount,
        )
    }
}
