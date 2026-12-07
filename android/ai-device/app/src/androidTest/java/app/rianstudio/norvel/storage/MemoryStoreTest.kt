package app.rianstudio.norvel.storage

import android.app.KeyguardManager

import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.rianstudio.norvel.ui.outcomeText
import app.rianstudio.norvel.chat.GenerationStopped
import app.rianstudio.norvel.chat.ModelEvent
import app.rianstudio.norvel.chat.TaskDraftRuns
import app.rianstudio.norvel.chat.TextModel
import app.rianstudio.norvel.chat.draftPreview
import app.rianstudio.norvel.chat.generateTaskDraft
import app.rianstudio.norvel.pairing.AccessError
import app.rianstudio.norvel.pairing.AccessFailure
import app.rianstudio.norvel.pairing.MemoryApi
import app.rianstudio.norvel.pairing.MemoryReply
import app.rianstudio.norvel.pairing.MemorySession
import app.rianstudio.norvel.pairing.OwnerState
import app.rianstudio.norvel.pairing.PairingAccess
import app.rianstudio.norvel.pairing.Scope

class MemoryStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "p0-04-test-" + UUID.randomUUID())
    private val keys = DeviceKeys(directory.name)
    private val client = UUID.randomUUID()
    private val authorize = {}
    private var now = 1_800_000_000_000L
    private val store = reopen()

    @After
    fun cleanFixture() {
        keys.keystore.deleteEntry(keys.identityAlias)
        keys.keystore.deleteEntry(keys.wrappingAlias)
        assertTrue(directory.deleteRecursively())
    }

    @Test fun sourceCandidatesRankAllNotesBeforePagingAndKeepOnlyChosenVersions() = runBlocking {
        store.initialize()
        suspend fun note(text: String): Memory {
            now++
            return checkNotNull(store.save(text).latest)
        }
        val lighting = note("packaging note ".repeat(20) + "living downlight quote, unselected marker.")
        val tiles = note("bathroom tiles")
        val exact = note("living lighting budget")
        val others = (1..21).map { note("living sofa v$it") }
        val expected = listOf(exact.memoryId) + others.reversed().map { it.memoryId } + lighting.memoryId
        repeat(2) {
            val first = store.localTaskSources("living lighting", 0, 20)
            val rest = store.localTaskSources("living lighting", 20, 20)
            assertEquals(expected, (first + rest).map { it.memoryId })
            assertFalse(first.first().related)
            assertTrue(rest.last().related)
            assertTrue(rest.last().excerpt.contains("living downlight quote"))
        }
        assertEquals(listOf(lighting.memoryId), store.localTaskSources("downlight", 0, 20).map { it.memoryId })
        assertEquals(listOf(tiles.memoryId), store.localTaskSources("tiles", 0, 20).map { it.memoryId })
        val selected = listOf(SelectedVersion(exact.memoryId, exact.revision), SelectedVersion(others[0].memoryId, 1))
        val task = store.createLocalTask(UUID.randomUUID(), "Organize selected notes", selected)
        val detail = reopen().localTaskDetail(task.taskId)
        assertEquals(selected.map { it.memoryId }.toSet(), detail.sources.map { it.memoryId }.toSet())
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        val assigned = store.assignLocalTask(task, owner.origin, client, UUID.fromString(store.installationId())) {}
        val accountDetail = store.accountTask(owner, UUID.fromString(assigned.taskId)) {}
        val received = mutableListOf<String>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = okio.Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
            received += body
            val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Organized draft [1,2]\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
            okhttp3.Response.Builder()
                .request(request)
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(okhttp3.ResponseBody.Companion.run { sse.toResponseBody(okhttp3.MediaType.Companion.run { "text/event-stream; charset=utf-8".toMediaType() }) })
                .build()
        }.build()
        assertEquals(0, received.size)
        val model = app.rianstudio.norvel.chat.DeepSeekChat(http)
        val generated = generateTaskDraft(model, "sk-local-fixture", draftPreview(accountDetail)) {}
        assertEquals("Organized draft [1,2]", generated.content)
        val sent = received.single()
        assertTrue(sent.contains("Organize selected notes"))
        assertTrue(sent.contains(exact.content))
        assertTrue(sent.contains(others[0].content))
        assertFalse(sent.contains("unselected marker"))
        assertFalse(sent.contains(tiles.content))
    }

    @Test fun taskSearchFiltersCurrentInstructionsWithinTheAccountBeforePaging() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("phrase only in source").latest)
        val sources = listOf(SelectedVersion(source.memoryId, 1))
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        val api = MemoryApi(store, owner)
        val session = MemorySession(client) {}
        suspend fun list(payload: String) = api.handle(request(UUID.randomUUID(), "task.list", payload), session)
        val ids = (1..12).map { index ->
            now++
            val id = UUID.randomUUID()
            store.createAccountTask(owner, id, if (index == 12) "old label" else "Room_% $index", sources) {}
            id
        }
        store.changeLocalTask(ids.last(), 1, TaskChange.Revise("Room_% updated")) {}
        store.cancelLocalTask(ids.first().toString())
        val otherId = UUID.randomUUID()
        store.createAccountTask(owner.copy(registration = UUID.randomUUID().toString()), otherId, "Room_% other", sources) {}
        store.createLocalTask(UUID.randomUUID(), "Room_% local", sources)
        store.createAccountTask(owner, UUID.randomUUID(), "RoomAB", sources) {}
        val first = response(list("""{"query":"rOoM_%"}""")).getAsJsonObject("result")
        assertTrue(first.get("supports_search").asBoolean)
        fun idsOf(result: com.google.gson.JsonObject) = result.getAsJsonArray("items").map { it.asJsonObject.get("task_id").asString }
        assertTrue(first.get("supports_task_id_search").asBoolean)
        val fullId = ids.last().toString().uppercase()
        assertEquals(listOf(ids.last().toString()), idsOf(response(list("""{"query":"$fullId"}""")).getAsJsonObject("result")))
        assertEquals(listOf(ids.last().toString()), store.listLocalTasks(null, 10, fullId).map { it.taskId })
        assertEquals(listOf(ids.last().toString()), store.generationChoices(owner, null, 10, fullId) {}.map { it.task.taskId })
        for (term in listOf(fullId.take(8), otherId.toString())) {
            assertTrue(idsOf(response(list("""{"query":"$term"}""")).getAsJsonObject("result")).isEmpty())
        }
        assertEquals(ids.reversed().take(10).map(UUID::toString), idsOf(first))
        val cursor = first.get("next_cursor").asString
        val last = response(list("""{"query":"rOoM_%","cursor":"$cursor"}""")).getAsJsonObject("result")
        assertEquals(ids.reversed().drop(10).map(UUID::toString), idsOf(last))
        assertEquals("cancelled", last.getAsJsonArray("items").last().asJsonObject.get("state").asString)
        assertTrue(last.get("next_cursor").isJsonNull)
        for (term in listOf("old label", "phrase only in source")) {
            assertTrue(idsOf(response(list("""{"query":"$term"}""")).getAsJsonObject("result")).isEmpty())
        }
        assertEquals(14, store.listLocalTasks(null, 20, "room_%").size)
        for (invalid in listOf("{}", "null", "42", "\"\"", "\"  \"", "\"" + "\u4e00".repeat(86) + "\"")) {
            assertEquals(400, list("""{"query":$invalid}""").status)
        }
        val denied = api.handle(request(UUID.randomUUID(), "task.list", """{"query":"room"}"""),
            MemorySession(client) { if (it == Scope.MEMORY_READ) throw AccessFailure(AccessError.FORBIDDEN) })
        assertEquals(403, denied.status)
        assertFalse(response(denied).has("result"))
    }

    @Test fun taskListShowsCommittedDraftStateWithoutReturningSourceOrDraftText() = runBlocking {
        store.initialize()
        val note = checkNotNull(store.save("summary private source").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        val id = UUID.randomUUID()
        val row = store.createAccountTask(owner, id, "summary requirement", listOf(SelectedVersion(note.memoryId, 1))) {}
        val api = MemoryApi(store, owner)
        suspend fun checkStatus(expected: String, deleted: Boolean = false) {
            val reply = api.handle(request(UUID.randomUUID(), "task.list", """{"query":"requirement"}"""), MemorySession(client) {})
            val item = response(reply).getAsJsonObject("result").getAsJsonArray("items").single().asJsonObject
            val fields = setOf("task_id", "instruction", "instruction_revision", "state", "summary_status")
            assertEquals(if (deleted) fields + "saved_memory_deleted" else fields, item.keySet())
            if (deleted) assertTrue(item.get("saved_memory_deleted").asBoolean)
            assertEquals(id.toString(), item.get("task_id").asString)
            assertEquals(expected, item.get("summary_status").asString)
            val local = reopen().localTaskSummaries(null, 10).page.single()
            assertEquals(if (deleted) "saved_deleted" else expected, local.summaryStatus)
        }
        checkStatus("no_draft")
        val draft = store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "private draft [1]") {}
        checkStatus("draft_ready")
        val saved = store.saveLocalDraft(id, UUID.fromString(draft.draftId), "private saved memory") {}
        checkStatus("saved")
        val removed = store.prepareMutation(client, MutationKind.DELETE) {}
        store.mutateMemory(client, UUID.fromString(removed.requestId), MemoryMutation.Delete(UUID.fromString(saved.memoryId))) {}
        checkStatus("saved", deleted = true)
        val detail = response(api.handle(request(UUID.randomUUID(), "task.get", """{"task_id":"$id"}"""),
            MemorySession(client) {})).getAsJsonObject("result").getAsJsonObject("draft")
        assertEquals(saved.memoryId, detail.get("saved_memory_id").asString)
        assertEquals(draft.content, detail.get("content").asString)
        assertTrue(detail.get("saved_memory_deleted").asBoolean)
        store.correctMemory(note.memoryId, 1, "corrected source")
        checkStatus("source_changed")
        store.changeLocalTask(id, row.instructionRevision, TaskChange.Cancel) {}
        checkStatus("cancelled")
        expect(MemoryIssue.NOT_FOUND) { store.getMemory(UUID.fromString(saved.memoryId)) {} }
    }

    @Test fun unassignedTaskKeepsItsRevisionWhenLocalApprovalIsLost() = runBlocking {
        store.initialize()
        val input = checkNotNull(store.save("local revision source").latest)
        val id = UUID.randomUUID()
        store.createLocalTask(id, "offline requirement", listOf(SelectedVersion(input.memoryId, 1)))
        var checks = 0
        try {
            store.changeLocalTask(id, 1, TaskChange.Revise("interrupted edit")) {
                if (++checks == 2) throw MemoryFailure(MemoryIssue.CONFLICT)
            }
            throw AssertionError("Interrupted revision committed")
        } catch (failure: MemoryFailure) { assertEquals(MemoryIssue.CONFLICT, failure.issue) }
        assertEquals("offline requirement", reopen().localTaskDetail(id.toString()).task.currentInstruction)
        val revised = store.changeLocalTask(id, 1, TaskChange.Revise("updated offline")) {}
        assertNull(revised.ownerRegistration)
        assertEquals(2, revised.instructionRevision)
        assertEquals(revised, reopen().changeLocalTask(id, 1, TaskChange.Revise("updated offline")) {})
        val reminder = store.setReminder(revised, null, UUID.randomUUID(), now + 3_600_000)
        checks = 0
        try {
            store.changeLocalTask(id, 2, TaskChange.Cancel) {
                if (++checks == 2) throw MemoryFailure(MemoryIssue.CONFLICT)
            }
            throw AssertionError("Interrupted cancellation committed")
        } catch (failure: MemoryFailure) { assertEquals(MemoryIssue.CONFLICT, failure.issue) }
        assertEquals(revised, reopen().localTaskDetail(id.toString()).task)
        assertEquals(reminder, reopen().taskReminder(id.toString()))
        val cancelled = store.changeLocalTask(id, 2, TaskChange.Cancel) {}
        assertEquals(cancelled, reopen().changeLocalTask(id, 2, TaskChange.Cancel) {})
        assertTrue(store.taskReminder(id.toString())?.closedAt != null)
        try {
            store.changeLocalTask(id, 2, TaskChange.Revise("late edit")) {}
            throw AssertionError("Cancelled task changed")
        } catch (failure: MemoryFailure) { assertEquals(MemoryIssue.CONFLICT, failure.issue) }
    }

    @Test fun generationChoicesFilterBeforePagingAndBindTheDisplayedDraft() = runBlocking {
        store.initialize()
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        val valid = checkNotNull(store.save("generation source").latest)
        val changed = checkNotNull(store.save("changed generation source").latest)
        val removed = checkNotNull(store.save("removed generation source").latest)
        suspend fun task(label: String, source: Memory = valid, account: AccountTaskOwner = owner): DraftTask {
            now++
            return store.createAccountTask(account, UUID.randomUUID(), label, listOf(SelectedVersion(source.memoryId, 1))) {}
        }
        val expected = (1..12).map { task("candidate $it") }.reversed()
        task("different registration", account = owner.copy(registration = UUID.randomUUID().toString()))
        task("different origin", account = owner.copy(origin = "https://other.invalid/"))
        repeat(12) { store.cancelLocalTask(task("ended $it").taskId) }
        task("corrected source", changed)
        task("deleted source", removed)
        store.correctMemory(changed.memoryId, 1, "current content")
        val receipt = store.prepareMutation(client, MutationKind.DELETE) {}
        store.mutateMemory(client, UUID.fromString(receipt.requestId), MemoryMutation.Delete(UUID.fromString(removed.memoryId))) {}
        val first = store.generationChoices(owner, null, 11) {}
        assertEquals(expected.take(11), first.map { it.task })
        val cursor = first[9].task.let { MemoryCursor(it.createdAt, UUID.fromString(it.taskId)) }
        assertEquals(expected.drop(10), store.generationChoices(owner, cursor, 11) {}.map { it.task })
        val oldest = expected.last()
        store.changeLocalTask(UUID.fromString(oldest.taskId), 1, TaskChange.Revise("Changed to 100%_procurement")) {}
        task("unrelated 100XXprocurement")
        task("hidden 100%_procurement", account = owner.copy(registration = UUID.randomUUID().toString()))
        assertEquals(listOf(oldest.taskId), store.generationChoices(owner, null, 1, "%_procurement") {}.map { it.task.taskId })
        assertEquals(expected.dropLast(1).map { it.taskId },
            store.generationChoices(owner, null, 11, "CANDIDATE") {}.map { it.task.taskId })
        try {
            store.generationChoices(owner, null, 1, "\u91c7".repeat(86)) {}
            throw AssertionError("Oversized picker search was accepted")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.INVALID_TEXT, failure.issue) }
        val choice = first.first()
        val id = UUID.fromString(choice.task.taskId)
        suspend fun detail() = store.accountTask(owner, id) {}
        assertTrue(choice.matches(detail()))
        assertEquals(1, choice.sourceCount)
        assertFalse(choice.copy(sourceCount = 2).matches(detail()))
        val draft = store.storeGeneratedDraft(owner, detail(), "ready [1]") {}
        assertFalse(choice.matches(detail()))
        val ready = store.generationChoices(owner, null, 1, "candidate") {}.single()
        assertEquals(draft.draftId, ready.draftId)
        store.saveLocalDraft(id, UUID.fromString(draft.draftId), "reviewed") {}
        assertFalse(ready.matches(detail()))
        val saved = store.generationChoices(owner, null, 1, "candidate") {}.single()
        assertTrue(saved.savedMemoryId != null && saved.matches(detail()))
    }

    @Test fun accountReminderQueueFiltersBeforePagingAndRechecksReadGrant() = runBlocking {
        store.initialize()
        val memory = checkNotNull(store.save("queue private source marker").latest)
        val sources = listOf(SelectedVersion(memory.memoryId, 1))
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val api = MemoryApi(store, owner)
        val allowed = MemorySession(client) {}
        suspend fun list(endpoint: MemoryApi = api, payload: String = "{}", session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), "task.reminder.list", payload), session)
        suspend fun schedule(index: Int, account: AccountTaskOwner?, due: Long): Pair<DraftTask, TaskReminder> {
            val id = UUID(0, index.toLong())
            val instruction = "review-$index"
            val task = if (account == null) store.createLocalTask(id, instruction, sources)
                else store.createAccountTask(account, id, instruction, sources) {}
            return task to store.setReminder(task, null, UUID.randomUUID(), due)
        }
        val due = now + 600_000
        schedule(1, null, due - 1000)
        schedule(2, owner.copy(registration = UUID.randomUUID().toString()), due - 1000)
        schedule(3, owner.copy(origin = "https://other.invalid/"), due - 1000)
        store.closeReminder(schedule(4, owner, due - 1000).second)
        store.cancelLocalTask(schedule(5, owner, due - 1000).first.taskId)
        val owned = (10..20).map { schedule(it, owner, due).first.taskId }
        assertNull(store.latestDueReviewToken(owner, due - 1))
        assertEquals(store.taskReminder(owned.last())!!.token, store.latestDueReviewToken(owner, due))
        val capabilities = response(api.handle(request(UUID.randomUUID(), "task.list", "{}"), allowed)).getAsJsonObject("result")
        assertTrue(capabilities.get("supports_reminder_list").asBoolean)
        val page = response(list()).getAsJsonObject("result")
        val rows = page.getAsJsonArray("items").map { it.asJsonObject }
        assertEquals(owned.take(10), rows.map { it.get("task_id").asString })
        assertTrue(rows.all { it.keySet() == setOf("task_id", "instruction", "due_at") })
        val cursor = page.get("next_cursor").asString
        assertEquals("$due:${owned[9]}", cursor)
        val last = response(list(payload = """{"cursor":"$cursor"}""")).getAsJsonObject("result")
        assertEquals(owned.last(), last.getAsJsonArray("items").single().asJsonObject.get("task_id").asString)
        assertTrue(last.get("next_cursor").isJsonNull)
        assertEquals(400, list(MemoryApi(store)).status)
        assertEquals(400, list(payload = """{"owner":"another"}""").status)
        assertEquals(400, list(payload = """{"cursor":"0:bad"}""").status)
        var checks = 0
        val revoked = MemorySession(client) { scope ->
            if (scope == Scope.MEMORY_READ && ++checks == 3) throw AccessFailure(AccessError.FORBIDDEN)
        }
        val denied = list(session = revoked)
        assertEquals(403, denied.status)
        assertFalse(response(denied).has("result"))
    }

    @Test fun activeReminderPagesOrderTiesAndOmitClosedAndCancelledTasks() = runBlocking {
        store.initialize()
        val memory = checkNotNull(store.save("queue-source").latest)
        val source = listOf(SelectedVersion(memory.memoryId, 1))
        val tasks = (1..6).map { index ->
            val task = store.createLocalTask(UUID(0, index.toLong()), "queue $index", source)
            val due = now + if (index == 3) 1_000 else 2_000
            task to store.setReminder(task, null, UUID.randomUUID(), due)
        }
        store.closeReminder(tasks[4].second)
        store.cancelLocalTask(tasks[5].first.taskId)
        now += 1_500
        val first = reopen().activeReminders(null, 2)
        assertEquals(listOf("queue 3", "queue 1"), first.map { it.instruction })
        assertEquals(first.first(), store.nextReminder())
        val second = store.activeReminders(first.last().cursor, 2)
        assertEquals(listOf("queue 2", "queue 4"), second.map { it.instruction })
        assertTrue(store.activeReminders(second.last().cursor, 2).isEmpty())
        store.setReminder(tasks[0].first, tasks[0].second, UUID.randomUUID(), now + 4_000)
        assertEquals(listOf("queue 3", "queue 2", "queue 4", "queue 1"),
            store.activeReminders(null, 8).map { it.instruction })
    }

    @Test fun calendarPagesPreserveApprovalOrderAndTaskIsolationWhenTheClockMoves() = runBlocking {
        store.initialize()
        val memory = checkNotNull(store.save("history source").latest)
        val sources = listOf(SelectedVersion(memory.memoryId, 1))
        val task = store.createLocalTask(UUID.randomUUID(), "history", sources)
        val other = store.createLocalTask(UUID.randomUUID(), "other", sources)
        val reminder = store.setReminder(task, null, UUID.randomUUID(), now + 3_600_000)
        val otherReminder = store.setReminder(other, null, UUID.randomUUID(), now + 3_600_000)
        suspend fun add(target: DraftTask, entry: TaskReminder): CalendarHandoff = store.openCalendarReview(
            UUID.randomUUID(), target, entry, "fixture/Editor", "signer", EditorPreviewTime(now)) { false }
        val first = add(task, reminder)
        add(other, otherReminder)
        val second = add(task, reminder)
        val third = add(task, reminder)
        val page = reopen().calendarHistory(task.taskId, null, 2)
        assertEquals(listOf(third, second), page.map { it.receipt })
        now -= 1000
        val newest = add(task, reminder)
        assertEquals(newest, reopen().lastCalendarHandoff(task.taskId))
        val older = reopen().calendarHistory(task.taskId, page.last().position, 2)
        assertEquals(listOf(first), older.map { it.receipt })
        assertTrue(store.calendarHistory(task.taskId, older.last().position, 2).isEmpty())
        store.cancelLocalTask(task.taskId)
        assertEquals(listOf(newest, third, second, first), store.calendarHistory(task.taskId, null, 8).map { it.receipt })
    }

    @Test fun mailHistoryPagesSurviveNewApprovalsAndIsolateTasks() = runBlocking {
        store.initialize()
        val note = checkNotNull(store.save("mail history fixture").latest)
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        suspend fun fixture(): TaskDetail {
            val id = UUID.randomUUID()
            store.createAccountTask(owner, id, "mail history", listOf(SelectedVersion(note.memoryId, 1))) {}
            store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "draft [1]") {}
            return store.localTaskDetail(id.toString())
        }
        suspend fun add(detail: TaskDetail): MailHandoff = store.openMailDraft(UUID.randomUUID(), detail,
            "fixture@example.invalid", "fixture/Mail", "signer", EditorPreviewTime(now)) { _, _ -> false }
        val detail = fixture()
        val other = fixture()
        val taskId = detail.task.taskId
        val first = add(detail)
        val second = add(detail)
        val otherReceipt = add(other)
        val third = add(detail)
        val page = reopen().mailHistory(taskId, null, 2)
        assertEquals(listOf(third, second), page.map { it.receipt })
        now -= 1000
        val newest = add(detail)
        val older = reopen().mailHistory(taskId, page.last().position, 2)
        assertEquals(listOf(first), older.map { it.receipt })
        assertTrue(store.mailHistory(taskId, older.last().position, 2).isEmpty())
        assertEquals(otherReceipt, store.mailHistory(other.task.taskId, null, 8).single().receipt)
        assertTrue(runCatching { store.mailHistory(taskId, 0, 8) }.exceptionOrNull() is IllegalArgumentException)
        store.cancelLocalTask(taskId)
        assertEquals(listOf(newest, third, second, first), reopen().mailHistory(taskId, null, 8).map { it.receipt })
    }

    @Test fun mailApprovalPreservesVersionTenAndConsumesOnlyThePreviewedDraft() = runBlocking {
        store.initialize()
        val note = checkNotNull(store.save("selected private source").latest)
        val owner = AccountTaskOwner("https://account.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        val task = store.createAccountTask(owner, id, "private instruction", listOf(SelectedVersion(note.memoryId, 1))) {}
        val reminder = store.setReminder(task, null, UUID.randomUUID(), now + 3_600_000)
        val calendar = store.openCalendarReview(UUID.randomUUID(), task, reminder, "fixture/Calendar", "signer", EditorPreviewTime(now)) { false }
        store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "reviewed mail [1]") {}
        val detail = store.localTaskDetail(task.taskId)
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '39ca0d80966eb228e7cabaddfa3a5b95' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=10")
        assertEquals(calendar, reopen().lastCalendarHandoff(task.taskId))
        assertEquals(reminder, reopen().taskReminder(task.taskId))
        assertEquals(detail, reopen().localTaskDetail(task.taskId))
        val address = "fixture@example.invalid"
        val request = UUID.randomUUID()
        var calls = 0
        suspend fun open(key: UUID, at: Long = now, to: String = address): MailHandoff =
            reopen().openMailDraft(key, detail, to, "fixture/Mail", "signer", EditorPreviewTime(at)) { recipient, body ->
                assertEquals(address, recipient)
                assertEquals(detail.draft?.content, body)
                calls++
                true
            }
        expect(MemoryIssue.CONFLICT) { open(request, now - EDITOR_APPROVAL_WINDOW - 1) }
        expect(MemoryIssue.CONFLICT) { open(request, now + 1) }
        val oldPreview = EditorPreviewTime(now - 30_000, android.os.SystemClock.elapsedRealtime() - EDITOR_APPROVAL_WINDOW - 1)
        expect(MemoryIssue.CONFLICT) {
            store.openMailDraft(request, detail, address, "fixture/Mail", "signer", oldPreview) { _, _ ->
                error("Expired elapsed time dispatched mail")
            }
        }
        assertEquals(null, store.lastMailHandoff(task.taskId))
        for (invalid in listOf("", "x@y.invalid,z@y.invalid", "a@b.invalid?bcc=x", "a@b.invalid\r\nBcc:x")) {
            assertTrue(runCatching { open(request, to = invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        for (invalid in listOf(" ", "a\u0000b", "\uD800", "\u91c7".repeat(1366))) {
            assertTrue(runCatching {
                store.openMailDraft(request, detail, address, "fixture/Mail", "signer", EditorPreviewTime(now), invalid) { _, _ ->
                    throw AssertionError("Dispatched invalid mail")
                }
            }.exceptionOrNull() is IllegalArgumentException)
        }
        val boundary = "\u91c7".repeat(1365) + " "
        assertTrue(validMailBody(boundary))
        val boundaryReceipt = store.openMailDraft(UUID.randomUUID(), detail, address, "fixture/Mail", "signer", EditorPreviewTime(now),
            boundary) { _, body -> assertEquals(boundary, body); false }
        assertEquals("unavailable", boundaryReceipt.outcome)
        assertEquals(detail, reopen().localTaskDetail(task.taskId))
        executeFixtureSql("CREATE TRIGGER fail_mail BEFORE INSERT ON mail_handoffs BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try { expectStorageFailure { open(request) } } finally { executeFixtureSql("DROP TRIGGER fail_mail") }
        assertEquals(0, calls)
        val outcomes = coroutineScope { (1..2).map { async { runCatching { open(request) } } }.awaitAll() }
        assertEquals(1, outcomes.count { it.isSuccess })
        assertEquals(MemoryIssue.CONFLICT, (outcomes.single { it.isFailure }.exceptionOrNull() as MemoryFailure).issue)
        val saved = checkNotNull(reopen().lastMailHandoff(task.taskId))
        assertEquals("opened", saved.outcome)
        assertEquals(address, saved.address)
        assertEquals(detail.draft?.draftId, saved.draftId)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("reviewed mail [1]".encodeToByteArray())
        assertEquals(java.util.Base64.getEncoder().encodeToString(digest), saved.bodyDigest)
        val interrupted = UUID.randomUUID()
        try {
            store.openMailDraft(interrupted, detail, address, "fixture/Mail", "signer", EditorPreviewTime(now)) { _, _ ->
                throw java.util.concurrent.CancellationException()
            }
            throw AssertionError("Expected interrupted handoff")
        } catch (_: java.util.concurrent.CancellationException) { }
        assertEquals("pending", reopen().lastMailHandoff(task.taskId)?.outcome)
        expect(MemoryIssue.CONFLICT) { open(interrupted) }
        store.storeGeneratedDraft(owner, detail, "replacement [1]") {}
        expect(MemoryIssue.CONFLICT) { open(UUID.randomUUID()) }
        val replacement = store.localTaskDetail(task.taskId)
        store.correctMemory(note.memoryId, 1, "new private source")
        expect(MemoryIssue.CONFLICT) {
            store.openMailDraft(UUID.randomUUID(), replacement, address, "fixture/Mail", "signer", EditorPreviewTime(now)) { _, _ ->
                throw AssertionError("Stale source dispatch")
            }
        }
        assertEquals(1, calls)
    }

    @Test fun handoffHistoryExplainsExpiryBetweenApprovalAndDispatch() = runBlocking {
        store.initialize()
        val note = checkNotNull(store.save("editor fixture").latest)
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        val task = store.createAccountTask(owner, id, "review", listOf(SelectedVersion(note.memoryId, 1))) {}
        store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "fixture [1]") {}
        val detail = store.localTaskDetail(task.taskId)
        val reminder = store.setReminder(task, null, UUID.randomUUID(), now + 90_000)
        var dispatchDelay = EDITOR_APPROVAL_WINDOW + 1
        val delayed = DeviceStore(context, directory, directory.name, clock = {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) now + dispatchDelay else now
        })
        val preview = EditorPreviewTime(now)
        val mailId = UUID.randomUUID()
        suspend fun mail() = delayed.openMailDraft(mailId, detail, "owner@example.invalid", "fixture/Mail", "signer", preview) { _, _ ->
            error("Expired mail dispatched")
        }
        suspend fun calendar(request: UUID) = delayed.openCalendarReview(request, task, reminder, "fixture/Calendar", "signer", preview) {
            error("Expired calendar dispatched")
        }
        val calendarId = UUID.randomUUID()
        assertEquals("preview_expired", mail().outcome)
        assertEquals("preview_expired", calendar(calendarId).outcome)
        dispatchDelay = 90_000
        assertEquals("reminder_due", calendar(UUID.randomUUID()).outcome)
        dispatchDelay = 0
        expect(MemoryIssue.CONFLICT) { mail() }
        expect(MemoryIssue.CONFLICT) { calendar(calendarId) }
        val mailHistory = reopen().mailHistory(task.taskId, null, 8)
        val calendarHistory = reopen().calendarHistory(task.taskId, null, 8)
        assertEquals("Approval expired before opening", mailHistory.single().receipt.outcomeText())
        assertEquals(listOf("Review time already reached before opening", "Approval expired before opening"), calendarHistory.map { it.receipt.outcomeText() })
    }

    @Test fun calendarHandoffConsumesOnceAndRechecksTaskAndReminder() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("calendar migration fixture").latest)
        val task = store.createLocalTask(UUID.randomUUID(), "Calendar fixture", listOf(SelectedVersion(source.memoryId, 1)))
        val reminder = store.setReminder(task, null, UUID.randomUUID(), now + 3_600_000)
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '161e64a9c03acc4d042128eb8993e186' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=9")
        assertEquals(reminder, reopen().taskReminder(task.taskId))
        var calls = 0
        val request = UUID.randomUUID()
        suspend fun open(id: UUID, at: Long, available: Boolean = true) =
            reopen().openCalendarReview(id, task, reminder, "fixture/Editor", "fixture-signer", EditorPreviewTime(at)) { calls++; available }
        expect(MemoryIssue.CONFLICT) { open(request, now - EDITOR_APPROVAL_WINDOW - 1) }
        expect(MemoryIssue.CONFLICT) { open(request, now + 1) }
        val oldPreview = EditorPreviewTime(now - 30_000, android.os.SystemClock.elapsedRealtime() - EDITOR_APPROVAL_WINDOW - 1)
        expect(MemoryIssue.CONFLICT) {
            store.openCalendarReview(request, task, reminder, "fixture/Editor", "signer", oldPreview) {
                error("Expired elapsed time dispatched calendar")
            }
        }
        assertTrue(store.lastCalendarHandoff(task.taskId) == null)
        executeFixtureSql("CREATE TRIGGER fail_calendar BEFORE INSERT ON calendar_handoffs BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            open(request, now)
            throw AssertionError("Expected storage failure")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.STORAGE_UNAVAILABLE, failure.issue) }
        assertEquals(0, calls)
        executeFixtureSql("DROP TRIGGER fail_calendar")
        assertEquals("unavailable", open(request, now, false).outcome)
        expect(MemoryIssue.CONFLICT) { open(request, now) }
        val opened = open(UUID.randomUUID(), now)
        assertEquals("opened", opened.outcome)
        assertEquals(opened, reopen().lastCalendarHandoff(task.taskId))
        assertEquals(2, calls)
        // A process loss after the claim leaves an encrypted pending entry. Retrying cannot dispatch it again.
        val interrupted = UUID.randomUUID()
        try {
            store.openCalendarReview(interrupted, task, reminder, "fixture/Editor", "fixture-signer", EditorPreviewTime(now)) {
                throw java.util.concurrent.CancellationException()
            }
            throw AssertionError("Expected interruption")
        } catch (_: java.util.concurrent.CancellationException) { }
        assertEquals("pending", reopen().lastCalendarHandoff(task.taskId)?.outcome)
        expect(MemoryIssue.CONFLICT) { open(interrupted, now) }
        store.setReminder(task, reminder, UUID.randomUUID(), now + 7_200_000)
        expect(MemoryIssue.CONFLICT) { open(UUID.randomUUID(), now) }
        store.cancelLocalTask(task.taskId)
        expect(MemoryIssue.CONFLICT) { open(UUID.randomUUID(), now) }
        assertEquals(2, calls)
    }

    @Test
    fun concurrentRetriesPersistOneRecordAndReceiptsSurviveReopen() = runBlocking {
        store.initialize()
        val ticket = prepare(MutationKind.CREATE)
        val results = coroutineScope {
            List(3) { async { reopen().mutateMemory(client, ticket, MemoryMutation.Create("  coffee  "), authorize) } }.awaitAll()
        }
        val result = results.first()
        assertTrue(results.all { it == result })
        val record = reopen().getMemory(UUID.fromString(result.memoryId), authorize)
        assertEquals("coffee", record.content)
        assertEquals("client", record.sourceKind)
        assertEquals(client.toString(), record.sourceId)
        assertEquals(1, reopen().listMemories(null, 50, authorize).items.size)
        expect(MemoryIssue.CONFLICT) { store.mutateMemory(client, ticket, MemoryMutation.Create("tea"), authorize) }
        expect(MemoryIssue.CONFLICT) { store.mutateMemory(client, ticket, MemoryMutation.Delete(UUID.randomUUID()), authorize) }
        expect(MemoryIssue.REQUEST_EXPIRED) { store.mutateMemory(UUID.randomUUID(), ticket, MemoryMutation.Create("coffee"), authorize) }
    }

    @Test
    fun localConfirmationIsIdempotentAndDoesNotRestoreADeletedRecord() = runBlocking {
        val identity = store.initialize().identity
        val draft = MemoryReviewTicket(issuedAt = now)
        expect(MemoryIssue.REQUEST_EXPIRED) {
            store.confirmMemory(MemoryReviewTicket(issuedAt = now + 1), "future")
        }
        val record = store.confirmMemory(draft, "  confirmed fixture  ")
        assertEquals("confirmed fixture", record.content)
        assertEquals("device", record.sourceKind)
        assertEquals(identity.deviceId, record.sourceId)
        assertEquals(record, reopen().confirmMemory(draft, "confirmed fixture"))
        assertEquals(listOf(record), store.listLocalMemories(null, 20).items)
        expect(MemoryIssue.CONFLICT) { store.confirmMemory(draft, "different content") }

        val delete = prepare(MutationKind.DELETE)
        store.mutateMemory(client, delete, MemoryMutation.Delete(UUID.fromString(record.memoryId)), authorize)
        expect(MemoryIssue.NOT_FOUND) { reopen().confirmMemory(draft, "confirmed fixture") }
        now += RECEIPT_WINDOW_MS
        prepare(MutationKind.CREATE)
        expect(MemoryIssue.REQUEST_EXPIRED) { reopen().confirmMemory(draft, "confirmed fixture") }
        assertTrue(store.listLocalMemories(null, 20).items.isEmpty())
    }

    @Test
    fun correctionsKeepProvenanceAndRejectCompetingOrDeletedVersions() = runBlocking {
        store.initialize()
        val receipt = store.mutateMemory(client, prepare(MutationKind.CREATE), MemoryMutation.Create("original"), authorize)
        val original = store.getMemory(UUID.fromString(receipt.memoryId), authorize)
        val newer = store.save("newer local record").latest
        val first = store.listLocalMemories(null, 1)
        val second = store.listLocalMemories(checkNotNull(first.next), 1)
        assertEquals(setOf(original, newer), (first.items + second.items).toSet())

        now += 42
        val attempts = coroutineScope {
            listOf("correction A", "correction B").map { text ->
                async { runCatching { reopen().correctMemory(original.memoryId, original.revision, text) } }
            }.awaitAll()
        }
        val corrected = attempts.single { it.isSuccess }.getOrThrow()
        val failure = attempts.single { it.isFailure }.exceptionOrNull() as MemoryFailure
        assertEquals(MemoryIssue.CONFLICT, failure.issue)
        assertEquals(original.copy(content = corrected.content, updatedAt = now, revision = original.revision + 1), corrected)
        assertEquals(corrected, reopen().getMemory(UUID.fromString(original.memoryId), authorize))
        assertEquals(corrected, store.correctMemory(original.memoryId, original.revision, corrected.content))
        assertEquals(corrected, store.correctMemory(original.memoryId, corrected.revision, corrected.content))

        val delete = prepare(MutationKind.DELETE)
        store.mutateMemory(client, delete, MemoryMutation.Delete(UUID.fromString(original.memoryId)), authorize)
        expect(MemoryIssue.NOT_FOUND) { store.correctMemory(original.memoryId, corrected.revision, "already deleted") }
    }

    @Test
    fun localConfirmationAndCorrectionRollBackOnWriteFailureAndCanRetry() = runBlocking {
        store.initialize()
        val draft = MemoryReviewTicket(issuedAt = now)
        executeFixtureSql(
            "CREATE TRIGGER reject_local_receipt BEFORE INSERT ON request_receipts BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        try {
            expectStorageFailure { store.confirmMemory(draft, "original fixture") }
            assertNull(reopen().read()?.latest)
        } finally {
            executeFixtureSql("DROP TRIGGER reject_local_receipt")
        }
        val original = store.confirmMemory(draft, "original fixture")
        executeFixtureSql("CREATE TRIGGER reject_correction BEFORE UPDATE ON memories BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            expectStorageFailure { store.correctMemory(original.memoryId, original.revision, "updated fixture") }
            assertEquals(original, reopen().read()?.latest)
        } finally {
            executeFixtureSql("DROP TRIGGER reject_correction")
        }
        val corrected = store.correctMemory(original.memoryId, original.revision, "updated fixture")
        assertEquals(corrected, reopen().read()?.latest)
        assertEquals(2, corrected.revision)
    }

    @Test
    fun localSearchMatchesLiteralChineseMixedCaseAndPunctuationAcrossPages() = runBlocking {
        store.initialize()
        val mixed = checkNotNull(store.save("\u4e0a\u6d77DeepSeek 100%_\u5b8c\u5de5").latest)
        val chinese = checkNotNull(store.save("\u6211\u5728\u6d77\u8fb9\u8bfb\u4e66").latest)
        val spaced = checkNotNull(store.save("\u4e0a\u6d77 live DeepSeek \u8bb0\u5f55").latest)
        store.save("\u5907\u7528 100xy '\u9879\u76ee'")

        assertEquals(listOf(mixed), store.listLocalMemories(null, 20, "  \u6d77deepseek ").items)
        assertEquals(listOf(mixed), store.listLocalMemories(null, 20, "%_").items)
        assertEquals(1, store.listLocalMemories(null, 20, "'\u9879\u76ee'").items.size)
        assertEquals(setOf(mixed, spaced), store.listLocalMemories(null, 20, "\u4e0a\u6d77").items.toSet())
        val first = store.listLocalMemories(null, 2, "\u6d77")
        val second = reopen().listLocalMemories(checkNotNull(first.next), 2, "\u6d77")
        assertEquals(2, first.items.size)
        assertEquals(1, second.items.size)
        assertEquals(setOf(mixed, chinese, spaced), (first.items + second.items).toSet())
        assertEquals((first.items + second.items).sortedByDescending { it.memoryId }, first.items + second.items)
        assertNull(second.next)
        assertTrue(store.listLocalMemories(null, 20, "\u672a\u6536\u5f55").items.isEmpty())
        assertEquals(store.listLocalMemories(null, 20), store.listLocalMemories(null, 20, "  "))
        try {
            store.listLocalMemories(null, 20, "\u6d77".repeat(86))
            throw AssertionError("Expected the UTF-8 query limit")
        } catch (failure: StoreFailure) {
            assertEquals(StoreIssue.INVALID_TEXT, failure.issue)
        }
    }

    @Test
    fun accountSourceSearchFiltersBeforePagingAndRechecksReadAccess() = runBlocking {
        store.initialize()
        val matching = listOf("\u6d77Room%_\u4e00", "\u6d77ROOM%_\u4e8c", "\u6d77room%_\u4e09").map { checkNotNull(store.save(it).latest) }
        store.save("\u6d77roomXY")
        val account = MemoryApi(store, AccountTaskOwner("https://accounts.invalid/", client.toString()))
        val allowed = MemorySession(client) {}
        suspend fun list(data: String, endpoint: MemoryApi = account, session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), "memory.list", data), session)
        val filter = """"query":"\u6d77room%_","limit":2"""
        val first = response(list("{$filter}")).getAsJsonObject("result")
        assertTrue(first.get("supports_search").asBoolean)
        val cursor = first.get("next_cursor").asString
        val last = response(list("""{$filter,"cursor":"$cursor"}""")).getAsJsonObject("result")
        assertTrue(last.get("next_cursor").isJsonNull)
        val ids = listOf(first, last).flatMap { page -> page.getAsJsonArray("items").map { it.asJsonObject.get("memory_id").asString } }
        assertEquals(matching.map { it.memoryId }.sortedDescending(), ids)
        val direct = MemoryApi(store)
        assertFalse(response(list("{}", direct)).getAsJsonObject("result").has("supports_search"))
        assertEquals(400, list("{$filter}", direct).status)
        for (invalid in listOf("null", "1", "\"  \"", "\"\\u0000\"", "\"" + "\u6d77".repeat(86) + "\"")) {
            assertEquals(400, list("""{"query":$invalid}""").status)
        }
        var checks = 0
        val revoked = MemorySession(client) {
            if (it == Scope.MEMORY_READ && ++checks == 4) throw AccessFailure(AccessError.REVOKED)
        }
        val denied = list("{$filter}", session = revoked)
        assertEquals(403, denied.status)
        assertFalse(response(denied).has("result"))
        store.correctMemory(matching.first().memoryId, 1, "revised title")
        val updated = response(list("""{"query":"revised"}""")).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(2, updated.single().asJsonObject.get("revision").asInt)
    }

    @Test
    fun accountTaskSourceSearchRanksAllNotesBeforePagingAndEnforcesAccess() = runBlocking {
        store.initialize()
        suspend fun note(text: String): Memory {
            now++
            return checkNotNull(store.save(text).latest)
        }
        val lighting = note("packaging note ".repeat(20) + "living downlight quote, unselected marker.")
        val tiles = note("bathroom tiles")
        val exact = note("living lighting budget")
        val others = (1..10).map { note("living sofa v$it") }
        val expected = listOf(exact.memoryId) + others.reversed().map { it.memoryId } + lighting.memoryId
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        val account = MemoryApi(store, owner)
        val allowed = MemorySession(client) {}
        suspend fun call(operation: String, data: String, endpoint: MemoryApi = account, session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), operation, data), session)

        val caps = response(call("memory.list", """{"limit":10}""")).getAsJsonObject("result")
        assertTrue(caps.get("supports_search").asBoolean)
        assertTrue(caps.get("supports_source_search").asBoolean)

        val direct = MemoryApi(store)
        val directCaps = response(call("memory.list", "{}", endpoint = direct)).getAsJsonObject("result")
        assertFalse(directCaps.has("supports_source_search"))
        val directReply = call("task.source.search", """{"query":"living lighting","offset":0,"limit":10}""", endpoint = direct)
        assertEquals(400, directReply.status)
        assertEquals("UNKNOWN_OPERATION", response(directReply).getAsJsonObject("error").get("code").asString)

        val first = response(call("task.source.search", """{"query":"living lighting","offset":0,"limit":10}""")).getAsJsonObject("result")
        assertEquals(10, first.get("next_offset").asInt)
        val second = response(call("task.source.search", """{"query":"living lighting","offset":10,"limit":10}""")).getAsJsonObject("result")
        assertTrue(second.get("next_offset").isJsonNull)
        val items = listOf(first, second).flatMap { page -> page.getAsJsonArray("items").map { it.asJsonObject } }
        assertEquals(expected, items.map { it.get("memory_id").asString })
        assertFalse(items.first().get("related").asBoolean)
        assertTrue(items.last().get("related").asBoolean)
        assertTrue(items.last().get("excerpt").asString.contains("living downlight quote"))
        assertFalse(items.any { it.get("memory_id").asString == tiles.memoryId })

        val singleChar = response(call("task.source.search", """{"query":"downlight"}""")).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(listOf(lighting.memoryId), singleChar.map { it.asJsonObject.get("memory_id").asString })
        assertFalse(singleChar.single().asJsonObject.get("related").asBoolean)
        val tileHit = response(call("task.source.search", """{"query":"tiles"}""")).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(listOf(tiles.memoryId), tileHit.map { it.asJsonObject.get("memory_id").asString })

        for (invalid in listOf(
            """{"query":"  "}""",
            """{"query":"\u0000"}""",
            """{"query":"${"\u6d77".repeat(86)}"}""",
            """{"offset":-1}""",
            """{"offset":2147483647}""",
            """{"limit":0}""",
            """{"limit":51}""",
            """{"extra":1}""",
        )) {
            assertEquals(invalid, 400, call("task.source.search", invalid).status)
        }

        val noRead = MemorySession(client) { if (it == Scope.MEMORY_READ) throw AccessFailure(AccessError.FORBIDDEN) }
        val forbidden = call("task.source.search", """{"query":"living lighting"}""", session = noRead)
        assertEquals(403, forbidden.status)
        assertFalse(response(forbidden).has("result"))

        var checks = 0
        val revokedAfterRead = MemorySession(client) {
            if (it == Scope.MEMORY_READ && ++checks == 4) throw AccessFailure(AccessError.REVOKED)
        }
        val revoked = call("task.source.search", """{"query":"living lighting"}""", session = revokedAfterRead)
        assertEquals(403, revoked.status)
        assertFalse(response(revoked).has("result"))

        now++
        store.correctMemory(exact.memoryId, exact.revision, "living lighting budget revision confirmed")
        val rankedUpdated = response(call("task.source.search", """{"query":"living lighting budget revision confirmed"}""")).getAsJsonObject("result")
            .getAsJsonArray("items").first().asJsonObject
        assertEquals(exact.memoryId, rankedUpdated.get("memory_id").asString)
        assertEquals(2, rankedUpdated.get("revision").asInt)
        assertFalse(rankedUpdated.get("related").asBoolean)
        assertTrue(rankedUpdated.get("excerpt").asString.contains("revision confirmed"))
        val updated = response(call("task.source.search", """{"query":"revision confirmed"}""")).getAsJsonObject("result")
            .getAsJsonArray("items").single().asJsonObject
        assertEquals(exact.memoryId, updated.get("memory_id").asString)
        assertEquals(2, updated.get("revision").asInt)
        assertTrue(updated.get("excerpt").asString.contains("revision confirmed"))

        val deleteTicket = prepare(MutationKind.DELETE)
        store.mutateMemory(client, deleteTicket, MemoryMutation.Delete(UUID.fromString(lighting.memoryId)), authorize)
        val afterDelete = response(call("task.source.search", """{"query":"downlight"}""")).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(0, afterDelete.size())
    }

    @Test
    fun localSearchReadsCommittedTextAndFailsClosedWithAMissingKey() = runBlocking {
        store.initialize()
        val draft = MemoryReviewTicket(issuedAt = now)
        val record = store.confirmMemory(draft, "Appointment at 3 PM")
        assertEquals(listOf(record), store.listLocalMemories(null, 20, "3 PM").items)
        val corrected = reopen().correctMemory(record.memoryId, record.revision, "Appointment at 5 PM")
        assertTrue(store.listLocalMemories(null, 20, "3 PM").items.isEmpty())
        assertEquals(listOf(corrected), store.listLocalMemories(null, 20, "5 PM").items)
        val delete = prepare(MutationKind.DELETE)
        store.mutateMemory(client, delete, MemoryMutation.Delete(UUID.fromString(record.memoryId)), authorize)
        assertTrue(reopen().listLocalMemories(null, 20, "Appointment").items.isEmpty())

        store.save("Still in encrypted vault")
        val encrypted = store.databaseFile.readBytes()
        keys.keystore.deleteEntry(keys.wrappingAlias)
        try {
            reopen().listLocalMemories(null, 20, "encrypted")
            throw AssertionError("Expected the key to be unavailable")
        } catch (failure: StoreFailure) {
            assertEquals(StoreIssue.KEY_UNAVAILABLE, failure.issue)
        }
        assertArrayEquals(encrypted, store.databaseFile.readBytes())
    }

    @Test
    fun deletionAndExpiredReceiptsNeverRecreateOldMemory() = runBlocking {
        store.initialize()
        val create = prepare(MutationKind.CREATE)
        val result = store.mutateMemory(client, create, MemoryMutation.Create("synthetic P0-04"), authorize)
        val memoryId = UUID.fromString(result.memoryId)
        val delete = prepare(MutationKind.DELETE)
        val deleted = store.mutateMemory(client, delete, MemoryMutation.Delete(memoryId), authorize)
        assertTrue(deleted.deleted)
        assertEquals(2, deleted.revision)
        assertEquals(deleted, reopen().mutateMemory(client, delete, MemoryMutation.Delete(memoryId), authorize))
        assertEquals(result.copy(deleted = true), reopen().mutateMemory(client, create, MemoryMutation.Create("synthetic P0-04"), authorize))
        expect(MemoryIssue.NOT_FOUND) { reopen().getMemory(memoryId, authorize) }
        now += RECEIPT_WINDOW_MS
        expect(MemoryIssue.REQUEST_EXPIRED) { reopen().mutateMemory(client, create, MemoryMutation.Create("synthetic P0-04"), authorize) }
        // Even if the wall clock is moved back, a pruned ID has no pending ticket.
        now -= RECEIPT_WINDOW_MS
        expect(MemoryIssue.REQUEST_EXPIRED) { reopen().mutateMemory(client, create, MemoryMutation.Create("synthetic P0-04"), authorize) }
        assertNull(reopen().read()?.latest)
    }

    @Test
    fun receiptWriteFailureRollsBackCreateAndDelete() = runBlocking {
        store.initialize()
        val ticket = prepare(MutationKind.CREATE)
        val content = MemoryMutation.Create("rollback fixture")
        receiptFailure(true)
        try {
            expectStorageFailure { store.mutateMemory(client, ticket, content, authorize) }
            assertNull(reopen().read()?.latest)
        } finally {
            receiptFailure(false)
        }
        val committed = store.mutateMemory(client, ticket, content, authorize)
        val id = UUID.fromString(committed.memoryId)
        val deletion = prepare(MutationKind.DELETE)
        receiptFailure(true)
        try {
            expectStorageFailure { store.mutateMemory(client, deletion, MemoryMutation.Delete(id), authorize) }
            assertEquals("rollback fixture", reopen().getMemory(id, authorize).content)
        } finally {
            receiptFailure(false)
        }
        assertTrue(store.mutateMemory(client, deletion, MemoryMutation.Delete(id), authorize).deleted)
    }

    @Test
    fun readGrantOnALockedDeviceReturnsNoMemory() = runBlocking {
        assumeTrue(context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        val session = MemorySession(client) { scope ->
            check(scope == Scope.DEVICE_READ || scope == Scope.MEMORY_READ)
        }
        try {
            store.listLocalMemories(null, 20, "locked fixture")
            throw AssertionError("Locked local search returned a page")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        try {
            store.localTaskSources("living lighting", 0, 20)
            throw AssertionError("Locked task source search returned candidates")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        val owner = AccountTaskOwner("https://accounts.invalid/", client.toString())
        try {
            store.changeLocalTask(UUID.randomUUID(), 1, TaskChange.Revise("locked edit")) {}
            throw AssertionError("Locked device revised a task")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        try {
            store.changeLocalTask(UUID.randomUUID(), 1, TaskChange.Cancel) {}
            throw AssertionError("Locked device cancelled a task")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        try {
            store.generationChoices(owner, null, 11) {}
            throw AssertionError("Locked device listed generation choices")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        try {
            store.saveLocalDraft(UUID.randomUUID(), UUID.randomUUID(), "locked fixture") {
                throw AssertionError("Locked draft reached review")
            }
            throw AssertionError("Locked save succeeded")
        } catch (failure: StoreFailure) { assertEquals(StoreIssue.LOCKED, failure.issue) }
        val filtered = MemoryApi(store, owner).handle(request(UUID.randomUUID(), "task.list", """{"query":"locked fixture"}"""), session)
        assertEquals(423, filtered.status)
        assertFalse(response(filtered).has("result"))
        val queue = MemoryApi(store, owner).handle(request(UUID.randomUUID(), "task.reminder.list", "{}"), session)
        assertEquals(423, queue.status)
        assertFalse(response(queue).has("result"))
        val detail = MemoryApi(store, owner).handle(request(UUID.randomUUID(), "task.get",
            """{"task_id":"${UUID.randomUUID()}"}"""), session)
        assertEquals(423, detail.status)
        assertFalse(response(detail).has("result"))
        val search = MemoryApi(store, owner).handle(request(UUID.randomUUID(), "memory.list", """{"query":"fixture"}"""), session)
        assertEquals(423, search.status)
        assertFalse(response(search).has("result"))
        val sourceSearch = MemoryApi(store, owner).handle(
            request(UUID.randomUUID(), "task.source.search", """{"query":"living lighting"}"""),
            session,
        )
        assertEquals(423, sourceSearch.status)
        assertFalse(response(sourceSearch).has("result"))
        val stop = MemoryApi(store, owner).handle(request(UUID.randomUUID(), "task.generation.stop",
            """{"task_id":"${UUID.randomUUID()}","run_id":"${UUID.randomUUID()}"}"""), MemorySession(client) {})
        assertEquals(423, stop.status)
        assertFalse(response(stop).has("result"))
        val api = MemoryApi(store)
        val requests = listOf(request(UUID.randomUUID(), "memory.list", "{}"),
            request(UUID.randomUUID(), "memory.get", """{"memory_id":"${UUID.randomUUID()}"}"""))
        for (body in requests) {
            val denied = api.handle(body, session)
            assertEquals(423, denied.status)
            assertEquals("DEVICE_LOCKED", response(denied).getAsJsonObject("error").get("code").asString)
            assertFalse(response(denied).has("result"))
        }
    }

    @Test
    fun scopedMemoryRequestsReadCurrentDeviceDataAndRespectRevocation() = runBlocking {
        store.initialize()
        val original = checkNotNull(store.save("synthetic first version").latest)
        val api = MemoryApi(store)
        val scopes = mutableSetOf(Scope.DEVICE_READ)
        val session = MemorySession(client) { scope ->
            if (scope !in scopes) throw AccessFailure(AccessError.FORBIDDEN)
        }
        suspend fun call(operation: String, payload: String = "{}") =
            api.handle(request(UUID.randomUUID(), operation, payload), session)
        fun denied(reply: MemoryReply) {
            assertEquals(403, reply.status)
            assertEquals("FORBIDDEN", response(reply).getAsJsonObject("error").get("code").asString)
            assertFalse(response(reply).has("result"))
        }
        val target = """{"memory_id":"${original.memoryId}"}"""
        denied(call("memory.list"))
        scopes.add(Scope.MEMORY_READ)
        val page = response(call("memory.list")).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(original.memoryId, page.single().asJsonObject.get("memory_id").asString)
        val updated = store.correctMemory(original.memoryId, original.revision, "synthetic corrected version")
        val detail = response(call("memory.get", target)).getAsJsonObject("result")
        assertEquals(updated.content, detail.get("content").asString)
        assertEquals(updated.revision, detail.get("revision").asInt)
        for (operation in listOf("memory.create", "memory.delete")) {
            denied(call("memory.prepare", """{"operation":"$operation"}"""))
        }
        scopes.remove(Scope.MEMORY_READ)
        denied(call("memory.get", target))
        denied(call("memory.list"))
    }

    @Test
    fun apiReportsCommitAndKeyFailuresWithoutSuccessOrDataLoss() = runBlocking {
        val identity = store.initialize().identity
        val access = PairingAccess(UUID.fromString(identity.deviceId), { now })
        access.open()
        val candidate = access.request((access.ownerState.value as OwnerState.Open).code)
        access.approve(candidate.clientId, allowMemory = true)
        val session = access.memorySession(checkNotNull(access.claim(candidate.claim)).token)
        val api = MemoryApi(store)
        val prepare = api.handle(
            request(UUID.randomUUID(), "memory.prepare", """{"operation":"memory.create"}"""), session,
        )
        assertEquals(200, prepare.status)
        val ticket = response(prepare).getAsJsonObject("result").get("mutation_request_id").asString
        val create = request(UUID.fromString(ticket), "memory.create", """{"content":"p0-06 synthetic rollback"}""")

        receiptFailure(true)
        try {
            assertApiError("STORAGE_UNAVAILABLE", api.handle(create, session))
            assertNull(reopen().read()?.latest)
        } finally {
            receiptFailure(false)
        }
        val committed = api.handle(create, session)
        assertEquals(200, committed.status)
        assertTrue(response(committed).get("ok").asBoolean)
        assertArrayEquals(committed.body, api.handle(create, session).body)

        val originalDatabase = store.databaseFile.readBytes()
        val envelope = File(directory, "provisioning")
        val originalEnvelope = envelope.readBytes()
        withKey { key ->
            key[0] = (key[0].toInt() xor 1).toByte()
            store.journal.seal(ProvisioningStage.READY, key, keys.wrappingKey(), keys.publicKeyId())
        }
        val list = request(UUID.randomUUID(), "memory.list", "{}")
        assertApiError("STORAGE_UNAVAILABLE", api.handle(list, session))
        assertArrayEquals(originalDatabase, store.databaseFile.readBytes())
        envelope.writeBytes(originalEnvelope)
        val recovered = api.handle(list, session)
        assertEquals(200, recovered.status)
        val items = response(recovered).getAsJsonObject("result").getAsJsonArray("items")
        assertEquals(1, items.size())
        val record = items[0].asJsonObject
        assertEquals("p0-06 synthetic rollback", record.get("content").asString)
        assertEquals(response(committed).getAsJsonObject("result").get("memory_id"), record.get("memory_id"))

        val databaseBeforeKeyRemoval = store.databaseFile.readBytes()
        keys.keystore.deleteEntry(keys.wrappingAlias)
        assertApiError("KEY_UNAVAILABLE", api.handle(list, session))
        assertArrayEquals(databaseBeforeKeyRemoval, store.databaseFile.readBytes())
        assertArrayEquals(originalEnvelope, envelope.readBytes())
        assertFalse(keys.keystore.containsAlias(keys.wrappingAlias))
    }

    @Test
    fun authorizationLostBeforeCommitRollsBackTheMutation() = runBlocking {
        store.initialize()
        val ticket = prepare(MutationKind.CREATE)
        val content = MemoryMutation.Create("revocation fixture")
        var checks = 0
        try {
            store.mutateMemory(client, ticket, content) {
                if (++checks == 3) throw AuthorizationLost()
            }
            throw AssertionError("Expected lost authorization")
        } catch (_: AuthorizationLost) {
            assertNull(reopen().read()?.latest)
        }
        assertFalse(reopen().mutateMemory(client, ticket, content, authorize).deleted)
    }

    @Test
    fun migrationPreservesVersionOneIdentityAndRecordsAndPaginationHandlesTimestampTies() = runBlocking {
        val identity = store.initialize().identity
        val old = checkNotNull(store.save("old memory").latest)
        withKey { key ->
            encryptedDriver(key).open(store.databaseFile.path).use {
                it.execSQL("DROP TABLE companion_memory")
                it.execSQL("DROP TABLE mail_handoffs")
                it.execSQL("DROP TABLE calendar_handoffs")
                it.execSQL("DROP TABLE task_reminders")
                it.execSQL("DROP TABLE task_drafts")
                it.execSQL("DROP TABLE draft_task_sources")
                it.execSQL("DROP TABLE draft_tasks")
                it.execSQL("DROP TABLE request_receipts")
                it.execSQL("DROP INDEX index_memories_created_at_memory_id")
                it.execSQL("UPDATE room_master_table SET identity_hash = 'fdced1493c7bc883c505f09bed8b4448' WHERE id = 42")
                it.execSQL("PRAGMA user_version=1")
            }
        }
        assertEquals(identity, reopen().read()?.identity)
        assertEquals(old, reopen().getMemory(UUID.fromString(old.memoryId), authorize))
        assertEquals(listOf(old), reopen().listLocalMemories(null, 20, "OLD").items)
        val newer = checkNotNull(store.save("same millisecond").latest)
        val first = store.listMemories(null, 1, authorize)
        val last = store.listMemories(checkNotNull(first.next), 1, authorize)
        assertNull(last.next)
        assertEquals(setOf(old, newer), (first.items + last.items).toSet())
        withKey { key ->
            encryptedDriver(key).open(store.databaseFile.path).use { db ->
                db.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(DEVICE_SCHEMA_VERSION.toLong(), it.getLong(0)) }
            }
        }
    }

    @Test
    fun taskSelectionRetriesCancellationAndSourceVersionsSurviveReopen() = runBlocking {
        store.initialize()
        val first = checkNotNull(store.save("fixture kitchen").latest)
        val second = checkNotNull(store.save("fixture nursery").latest)
        store.save("fixture unrelated")
        val refs = listOf(first, second).map { SelectedVersion(it.memoryId, it.revision) }
        val id = UUID.randomUUID()
        val tasks = coroutineScope {
            listOf(refs, refs.reversed()).map { async { reopen().createLocalTask(id, "sort rooms", it) } }.awaitAll()
        }
        val task = tasks.first()
        assertEquals(task, tasks.last())
        assertEquals(listOf(task), reopen().listLocalTasks(null, 20))
        assertEquals(setOf(first.content, second.content), store.localTaskDetail(task.taskId).sources.map { it.content }.toSet())
        expect(MemoryIssue.CONFLICT) { store.createLocalTask(id, "different", refs) }
        expect(MemoryIssue.CONFLICT) { store.createLocalTask(id, "sort rooms", refs.take(1)) }
        store.correctMemory(first.memoryId, first.revision, "updated fixture")
        expect(MemoryIssue.CONFLICT) { store.createLocalTask(UUID.randomUUID(), "stale", refs) }
        store.mutateMemory(client, prepare(MutationKind.DELETE), MemoryMutation.Delete(UUID.fromString(second.memoryId)), authorize)
        expect(MemoryIssue.NOT_FOUND) { store.createLocalTask(UUID.randomUUID(), "deleted", refs.takeLast(1)) }
        val details = reopen().localTaskDetail(task.taskId).sources.associateBy { it.memoryId }
        assertEquals(2, details.getValue(first.memoryId).currentRevision)
        assertNull(details.getValue(second.memoryId).currentRevision)
        assertTrue(details.values.all { it.revision == 1 && it.content == null })
        val cancelled = store.cancelLocalTask(task.taskId)
        assertEquals(now, cancelled.cancelledAt)
        now++
        assertEquals(cancelled, reopen().cancelLocalTask(task.taskId))
        assertEquals(cancelled, reopen().createLocalTask(id, "sort rooms", refs))
        assertEquals(listOf(cancelled), reopen().listLocalTasks(null, 20))
    }

    @Test
    fun migrateVersionTwoWithReceiptAndRollBackPartialTaskCreation() = runBlocking {
        store.initialize()
        val request = prepare(MutationKind.CREATE)
        val mutation = MemoryMutation.Create("fixture migrated")
        val receipt = store.mutateMemory(client, request, mutation, authorize)
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("DROP TABLE task_drafts")
        executeFixtureSql("DROP TABLE draft_task_sources")
        executeFixtureSql("DROP TABLE draft_tasks")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '0a9210ec8d30bbcb1a5a78a98f1c6e92' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=2")
        assertEquals(receipt, reopen().mutateMemory(client, request, mutation, authorize))
        val refs = listOf(SelectedVersion(receipt.memoryId, receipt.revision))
        val id = UUID.randomUUID()
        executeFixtureSql("CREATE TRIGGER reject_source BEFORE INSERT ON draft_task_sources BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            expectStorageFailure { store.createLocalTask(id, "draft", refs) }
            assertTrue(reopen().listLocalTasks(null, 20).isEmpty())
        } finally { executeFixtureSql("DROP TRIGGER reject_source") }
        val task = reopen().createLocalTask(id, "draft", refs)
        assertEquals(mutation.content, store.localTaskDetail(task.taskId).sources.single().content)
        assertEquals(1, store.snapshotForBackup().records.size)
    }

    @Test
    fun migrateUnownedTaskAndAssignOneOnlyAfterLiveVerification() = runBlocking {
        val device = UUID.fromString(store.initialize().identity.deviceId)
        val memory = checkNotNull(store.save("fixture source").latest)
        val refs = listOf(SelectedVersion(memory.memoryId, memory.revision))
        val first = store.createLocalTask(UUID.randomUUID(), "fixture one", refs)
        val second = store.createLocalTask(UUID.randomUUID(), "fixture two", refs)
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("DROP TABLE task_drafts")
        for (column in listOf("owner_origin", "owner_registration", "assigned_at", "instruction_revision", "revised_instruction")) {
            executeFixtureSql("ALTER TABLE draft_tasks DROP COLUMN $column")
        }
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '1a1de0c52f02169fbaece61681fd685f' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=3")
        assertEquals(setOf(first, second), reopen().unassignedLocalTasks(null, 20).toSet())
        val owner = UUID.randomUUID()
        val origin = "https://accounts.invalid/"
        expect(MemoryIssue.CONFLICT) { store.assignLocalTask(first, origin, owner, UUID.randomUUID()) {} }
        try {
            store.assignLocalTask(first, origin, owner, device) { throw AuthorizationLost() }
            throw AssertionError("Expected revoked registration to roll back")
        } catch (_: AuthorizationLost) {
            assertEquals(first, reopen().localTaskDetail(first.taskId).task)
        }
        val shared = store.assignLocalTask(first, origin, owner, device) {}
        assertEquals(owner.toString(), shared.ownerRegistration)
        assertEquals(origin, shared.ownerOrigin)
        assertEquals(now, shared.assignedAt)
        now++
        assertEquals(shared, reopen().assignLocalTask(first, origin, owner, device) {})
        assertEquals(listOf(second), reopen().unassignedLocalTasks(null, 20))
        expect(MemoryIssue.CONFLICT) { store.assignLocalTask(first, origin, UUID.randomUUID(), device) {} }
        expect(MemoryIssue.CONFLICT) { store.assignLocalTask(first, "https://other.invalid/", owner, device) {} }
        val id = UUID.fromString(second.taskId)
        store.changeLocalTask(id, 1, TaskChange.Revise("temporary revision")) {}
        val restored = store.changeLocalTask(id, 2, TaskChange.Revise(second.instruction)) {}
        expect(MemoryIssue.CONFLICT) { store.assignLocalTask(second, origin, owner, device) {} }
        assertNull(reopen().localTaskDetail(second.taskId).task.assignedAt)
        val cancelled = store.cancelLocalTask(second.taskId)
        expect(MemoryIssue.CONFLICT) { store.assignLocalTask(restored, origin, owner, device) {} }
        assertEquals(cancelled, reopen().unassignedLocalTasks(null, 10).single())
        assertEquals(owner.toString(), store.assignLocalTask(cancelled, origin, owner, device) {}.ownerRegistration)
    }

    @Test
    fun accountTaskReadsFilterOwnerBeforePaginationAndRecheckAuthorization() = runBlocking {
        val device = UUID.fromString(store.initialize().identity.deviceId)
        val selected = checkNotNull(store.save("Chosen fixture").latest)
        val refs = listOf(SelectedVersion(selected.memoryId, selected.revision))
        val origin = "https://accounts.invalid/"
        val registration = UUID.randomUUID()
        val owner = AccountTaskOwner(origin, registration.toString())
        val allowed = MemorySession(client) {}
        val api = MemoryApi(store, owner)
        suspend fun query(endpoint: MemoryApi, op: String, payload: String, session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), op, payload), session)
        val owned = (0..10).map {
            val task = store.createLocalTask(UUID.randomUUID(), "group $it", refs)
            store.assignLocalTask(task, origin, registration, device) {}
        }
        val privateTask = store.createLocalTask(UUID.randomUUID(), "private", refs)
        val other = store.createLocalTask(UUID.randomUUID(), "other", refs)
        store.assignLocalTask(other, origin, UUID.randomUUID(), device) {}
        val page = response(query(api, "task.list", "{}")).getAsJsonObject("result")
        val records = page.getAsJsonArray("items")
        assertEquals(10, records.size())
        val next = page.get("next_cursor").asString
        val last = response(query(api, "task.list", """{"cursor":"$next"}""")).getAsJsonObject("result")
        assertTrue(last.get("next_cursor").isJsonNull)
        val ids = (records.toList() + last.getAsJsonArray("items").toList()).map { it.asJsonObject.get("task_id").asString }
        assertEquals(owned.map { it.taskId }.toSet(), ids.toSet())
        assertEquals(11, ids.size)
        fun payload(id: String) = """{"task_id":"$id"}"""
        for (id in listOf(privateTask.taskId, other.taskId, UUID.randomUUID().toString())) {
            assertEquals(404, query(api, "task.get", payload(id)).status)
        }
        val id = owned.first().taskId
        assertEquals(404, query(MemoryApi(store, owner.copy(origin = "https://elsewhere.invalid/")), "task.get", payload(id)).status)
        assertEquals(400, query(MemoryApi(store), "task.list", "{}").status)
        assertEquals(400, query(api, "task.list", """{"owner":"other"}""").status)
        var checks = 0
        val revoked = MemorySession(client) { scope ->
            if (scope == Scope.MEMORY_READ && ++checks == 3) throw AccessFailure(AccessError.FORBIDDEN)
        }
        assertEquals(403, query(api, "task.get", payload(id), revoked).status)
        val source = response(query(api, "task.get", payload(id))).getAsJsonObject("result").getAsJsonArray("sources").single().asJsonObject
        assertEquals(selected.content, source.get("content").asString)
        store.correctMemory(selected.memoryId, selected.revision, "Updated")
        val changed = response(query(api, "task.get", payload(id))).getAsJsonObject("result").getAsJsonArray("sources").single().asJsonObject
        assertTrue(changed.get("content").isJsonNull)
        assertEquals(2, changed.get("current_revision").asInt)
        store.cancelLocalTask(id)
        assertEquals("cancelled", response(query(api, "task.get", payload(id))).getAsJsonObject("result").get("state").asString)
    }

    @Test
    fun accountTaskEditsAndCancellationRejectStaleWritesAndPreserveCreateRetries() = runBlocking {
        val device = UUID.fromString(store.initialize().identity.deviceId)
        val source = checkNotNull(store.save("fixture source").latest)
        val refs = listOf(SelectedVersion(source.memoryId, source.revision))
        val id = UUID.randomUUID()
        val origin = "https://accounts.invalid/"
        val registration = UUID.randomUUID()
        val reviewed = store.createLocalTask(id, "original", refs)
        val original = store.assignLocalTask(reviewed, origin, registration, device) {}
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("DROP TABLE task_drafts")
        executeFixtureSql("ALTER TABLE draft_tasks DROP COLUMN revised_instruction")
        executeFixtureSql("ALTER TABLE draft_tasks DROP COLUMN instruction_revision")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = 'a1e96b17f7b30ea40eeeb3a2489eb478' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=4")
        val owner = AccountTaskOwner(origin, registration.toString())
        assertEquals(original, reopen().accountTask(owner, id) {}.task)
        val api = MemoryApi(store, owner)
        val allowed = MemorySession(client) {}
        suspend fun change(op: String, rev: Int, text: String? = null, session: MemorySession = allowed): MemoryReply {
            val extra = text?.let { ""","instruction":"$it"""" }.orEmpty()
            return api.handle(request(UUID.randomUUID(), op, """{"task_id":"$id","expected_revision":$rev$extra}"""), session)
        }
        val noWrite = MemorySession(client) { if (it == Scope.MEMORY_WRITE) throw AccessFailure(AccessError.FORBIDDEN) }
        assertEquals(403, change("task.revise", 1, "denied", noWrite).status)
        assertEquals(400, change("task.revise", 0, "invalid").status)
        assertEquals(400, change("task.revise", 1, " ").status)
        var checks = 0
        val revoked = MemorySession(client) {
            if (it == Scope.MEMORY_WRITE && ++checks == 3) throw AccessFailure(AccessError.REVOKED)
        }
        assertEquals(403, change("task.cancel", 1, session = revoked).status)
        assertEquals(original, reopen().accountTask(owner, id) {}.task)
        expect(MemoryIssue.NOT_FOUND) {
            store.changeAccountTask(owner.copy(registration = UUID.randomUUID().toString()), id, 1, TaskChange.Cancel) {}
        }
        val replies = coroutineScope {
            listOf("rooms", "items").map { async { change("task.revise", 1, it) } }.awaitAll()
        }
        assertEquals(listOf(200, 409), replies.map { it.status }.sorted())
        val edited = reopen().accountTask(owner, id) {}.task
        assertEquals(2, edited.instructionRevision)
        assertEquals(edited, reopen().createLocalTask(id, "original", refs))
        assertEquals(200, change("task.revise", 1, edited.currentInstruction).status)
        assertEquals(409, change("task.cancel", 1).status)
        assertEquals(200, change("task.cancel", 2).status)
        val cancelled = reopen().accountTask(owner, id) {}
        assertEquals(now, cancelled.task.cancelledAt)
        now++
        assertEquals(200, change("task.cancel", 2).status)
        assertEquals(409, change("task.revise", 2, "late").status)
        assertEquals(cancelled, reopen().accountTask(owner, id) {})
        assertEquals(source.content, cancelled.sources.single().content)
    }

    @Test
    fun generatedDraftMigratesAndIsBoundToOwnerSourceAndInstruction() = runBlocking {
        val device = UUID.fromString(store.initialize().identity.deviceId)
        val registration = UUID.randomUUID()
        val owner = AccountTaskOwner("https://accounts.invalid/", registration.toString())
        val id = UUID.randomUUID()
        val source = checkNotNull(store.save("Test lamp").latest)
        val reviewed = store.createLocalTask(id, "Shopping", listOf(SelectedVersion(source.memoryId, 1)))
        store.assignLocalTask(reviewed, owner.origin, registration, device) {}
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("DROP TABLE task_drafts")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '94cb37f64d1b1a61bf7da1db6c05c20b' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=5")
        val initial = reopen().accountTask(owner, id) {}
        assertNull(initial.draft)
        expect(MemoryIssue.NOT_FOUND) {
            store.storeGeneratedDraft(owner.copy(registration = UUID.randomUUID().toString()), initial, "Unauthorized [1]") {}
        }
        var checks = 0
        try {
            store.storeGeneratedDraft(owner, initial, "Revoked [1]") { if (++checks == 2) throw AuthorizationLost() }
            throw AssertionError("Expected rollback")
        } catch (_: AuthorizationLost) {
            assertNull(reopen().localTaskDetail(id.toString()).draft)
        }
        val generated = store.storeGeneratedDraft(owner, initial, "Lamp [1]") {}
        assertEquals(generated, reopen().accountTask(owner, id) {}.draft)
        assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
        assertEquals(1, store.snapshotForBackup().records.size)
        expect(MemoryIssue.CONFLICT) { store.storeGeneratedDraft(owner, initial, "Late [1]") {} }
        store.changeAccountTask(owner, id, 1, TaskChange.Revise("By room")) {}
        val revised = reopen().accountTask(owner, id) {}
        assertNull(revised.draft)
        expect(MemoryIssue.CONFLICT) { store.storeGeneratedDraft(owner, initial, "Old instruction [1]") {} }
        store.storeGeneratedDraft(owner, revised, "Room [1]") {}
        store.correctMemory(source.memoryId, 1, "New lamp")
        val changed = reopen().accountTask(owner, id) {}
        assertNull(changed.draft)
        expect(MemoryIssue.CONFLICT) { store.storeGeneratedDraft(owner, revised, "Old source [1]") {} }
        expect(MemoryIssue.CONFLICT) { store.storeGeneratedDraft(owner, changed, "New source [1]") {} }
        store.changeAccountTask(owner, id, 2, TaskChange.Cancel) {}
        expect(MemoryIssue.CONFLICT) { store.storeGeneratedDraft(owner, changed, "Cancelled [1]") {} }
    }

    @Test
    fun accountCancelStopsStreamingBeforeAnyDraftCanCommit() = runBlocking {
        val device = UUID.fromString(store.initialize().identity.deviceId)
        val registration = UUID.randomUUID()
        val owner = AccountTaskOwner("https://accounts.invalid/", registration.toString())
        val source = checkNotNull(store.save("stream source").latest)
        val id = UUID.randomUUID()
        val reviewed = store.createLocalTask(id, "stream task", listOf(SelectedVersion(source.memoryId, source.revision)))
        store.assignLocalTask(reviewed, owner.origin, registration, device) {}
        val original = store.accountTask(owner, id) {}
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val model = TextModel { _, _ -> flow {
            try {
                emit(ModelEvent.Text("partial [1]"))
                started.complete(Unit)
                awaitCancellation()
            } finally { stopped.complete(Unit) }
        } }
        withTimeout(30_000) {
            supervisorScope {
                val generation = async {
                    TaskDraftRuns.run(owner, original) {
                        val text = generateTaskDraft(model, "fixture", draftPreview(original)) {
                            check(reopen().accountTask(owner, id) {} == original)
                        }
                        store.storeGeneratedDraft(owner, original, text.content) {}
                    }
                }
                started.await()
                val request = request(UUID.randomUUID(), "task.get", """{"task_id":"$id"}""")
                val active = MemoryApi(reopen(), owner).handle(request, MemorySession(UUID.randomUUID()) {})
                assertEquals("generating", response(active).getAsJsonObject("result").get("progress").asString)
                assertEquals("pending", TaskDraftRuns.describe(owner.copy(registration = UUID.randomUUID().toString()), original).state)
                assertTrue(runCatching { TaskDraftRuns.run(owner, original) { Unit } }.exceptionOrNull() is IllegalStateException)
                val reply = MemoryApi(reopen(), owner).handle(request(UUID.randomUUID(), "task.cancel",
                    """{"task_id":"$id","expected_revision":1}"""), MemorySession(client) {})
                assertEquals(200, reply.status)
                stopped.await()
                assertTrue(runCatching { generation.await() }.exceptionOrNull() is IllegalStateException)
            }
        }
        assertNull(reopen().localTaskDetail(id.toString()).draft)
        assertEquals("cancelled", TaskDraftRuns.describe(owner, reopen().accountTask(owner, id) {}).state)
        assertEquals("pending", TaskDraftRuns.describe(owner, original).state)
        assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
    }

    @Test
    fun stoppingOneGenerationKeepsTaskAndLateStopCannotCancelReplacement() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("source for a scoped stop").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        store.createAccountTask(owner, id, "keep this task", listOf(SelectedVersion(source.memoryId, 1))) {}
        val original = store.accountTask(owner, id) {}
        val api = MemoryApi(store, owner)
        val allowed = MemorySession(client) {}
        suspend fun detail() = response(api.handle(request(UUID.randomUUID(), "task.get",
            """{"task_id":"$id"}"""), allowed)).getAsJsonObject("result")
        suspend fun listed(): JsonObject {
            val reply = response(api.handle(request(UUID.randomUUID(), "task.list", "{}"), allowed))
            val row = reply.getAsJsonObject("result").getAsJsonArray("items").single().asJsonObject
            assertEquals(id.toString(), row["task_id"].asString)
            assertFalse(row.has("run_id"))
            return row
        }
        suspend fun stop(run: String, endpoint: MemoryApi = api, session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), "task.generation.stop", """{"task_id":"$id","run_id":"$run"}"""), session)
        suspend fun status(run: String): String {
            val result = response(stop(run)).getAsJsonObject("result")
            assertEquals(run, result.get("run_id").asString)
            return result.get("status").asString
        }
        withTimeout(60_000) {
            supervisorScope {
                val started = CompletableDeferred<Unit>()
                val first = async {
                    TaskDraftRuns.run(owner, original) {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }
                started.await()
                assertTrue(listed()["generating"].asBoolean)
                val firstId = detail().get("run_id").asString
                assertEquals(400, stop("broken").status)
                assertEquals(400, stop(firstId, MemoryApi(store)).status)
                assertEquals(404, stop(firstId, MemoryApi(store, owner.copy(origin = "https://other.invalid/"))).status)
                assertEquals(404, stop(firstId, MemoryApi(store, owner.copy(registration = UUID.randomUUID().toString()))).status)
                for (denied in listOf(Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
                    var checks = 0
                    val revoked = MemorySession(client) {
                        if (it == denied && ++checks == 3) throw AccessFailure(AccessError.REVOKED)
                    }
                    assertEquals(403, stop(firstId, session = revoked).status)
                }
                assertEquals("inactive", status(UUID.randomUUID().toString()))
                assertTrue(first.isActive)
                assertEquals("stop_requested", status(firstId))
                assertTrue(runCatching { first.await() }.exceptionOrNull() is GenerationStopped)
                assertEquals("inactive", status(firstId))
                assertFalse(listed().has("generating"))
                assertFalse(detail().has("run_id"))
                assertEquals(original, reopen().accountTask(owner, id) {})

                val running = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val committed = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val second = async {
                    TaskDraftRuns.run(owner, original) {
                        running.complete(Unit)
                        finish.await()
                        store.storeGeneratedDraft(owner, original, "saved draft [1]") {}
                        committed.complete(Unit)
                        release.await()
                    }
                }
                running.await()
                val secondId = detail().get("run_id").asString
                assertTrue(firstId != secondId)
                assertEquals("inactive", status(firstId))
                finish.complete(Unit)
                committed.await()
                val row = listed()
                assertFalse(row.has("generating"))
                assertEquals("draft_ready", row["summary_status"].asString)
                assertEquals("inactive", status(secondId))
                assertTrue(second.isActive)
                release.complete(Unit)
                second.await()
                assertEquals("draft_ready", detail().get("progress").asString)
                assertEquals("saved draft [1]", store.accountTask(owner, id) {}.draft?.content)
                assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
            }
        }
    }

    @Test
    fun clientCreatesOnlyForVerifiedOwnerAndSelectedVersions() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("selected").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        val api = MemoryApi(store, owner)
        val allowed = MemorySession(client) {}
        val item = """{"memory_id":"${source.memoryId}","revision":1}"""
        fun payload(taskId: UUID, refs: String, instruction: String = "sort") =
            """{"task_id":"$taskId","instruction":"$instruction","sources":[$refs]}"""
        suspend fun create(data: String, endpoint: MemoryApi = api, session: MemorySession = allowed) =
            endpoint.handle(request(UUID.randomUUID(), "task.create", data), session)
        val data = payload(id, item)
        assertEquals(400, create(data, MemoryApi(store)).status)
        for (scope in listOf(Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
            assertEquals(403, create(data, session = MemorySession(client) {
                if (it == scope) throw AccessFailure(AccessError.FORBIDDEN)
            }).status)
        }
        for (refs in listOf("", "$item,$item", "null", "[" + item + "]", item.replace(":1}", ":0}"))) {
            assertEquals(400, create(payload(id, refs)).status)
        }
        var writes = 0
        assertEquals(403, create(data, session = MemorySession(client) {
            if (it == Scope.MEMORY_WRITE && ++writes == 3) throw AccessFailure(AccessError.REVOKED)
        }).status)
        assertTrue(store.listLocalTasks(null, 10).isEmpty())
        val created = response(create(data)).getAsJsonObject("result")
        assertEquals(id.toString(), created.get("task_id").asString)
        assertTrue(reopen().unassignedLocalTasks(null, 10).isEmpty())
        assertEquals(source.content, reopen().accountTask(owner, id) {}.sources.single().content)
        assertEquals(409, create(payload(id, item, "different")).status)
        assertEquals(404, create(data, MemoryApi(store, owner.copy(registration = UUID.randomUUID().toString()))).status)
        val unassigned = UUID.randomUUID()
        store.createLocalTask(unassigned, "sort", listOf(SelectedVersion(source.memoryId, 1)))
        assertEquals(404, create(payload(unassigned, item)).status)
        store.correctMemory(source.memoryId, 1, "updated")
        assertEquals(409, create(payload(UUID.randomUUID(), item)).status)
        assertEquals(created, response(create(data)).getAsJsonObject("result"))
        assertEquals(1, store.accountTasks(owner, null, 10) {}.size)
    }

    @Test fun localAndClientDraftReviewsCommitOnlyOneVersion() = runBlocking {
        val identity = store.initialize().identity
        val note = checkNotNull(store.save("review source fixture").latest)
        val owner = AccountTaskOwner("https://fixture.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        store.createAccountTask(owner, id, "local draft fixture", listOf(SelectedVersion(note.memoryId, 1))) {}
        suspend fun generate() = UUID.fromString(store.storeGeneratedDraft(owner, store.accountTask(owner, id) {}, "draft [1]") {}.draftId)
        val first = generate()
        var checks = 0
        expect(MemoryIssue.CONFLICT) {
            store.saveLocalDraft(id, first, "closed review") { if (++checks == 2) throw MemoryFailure(MemoryIssue.CONFLICT) }
        }
        assertEquals(listOf(note), reopen().listLocalMemories(null, 10).items)
        executeFixtureSql("CREATE TRIGGER fail_local_draft BEFORE UPDATE ON task_drafts BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try { expectStorageFailure { store.saveLocalDraft(id, first, "retry") {} } }
        finally { executeFixtureSql("DROP TRIGGER fail_local_draft") }
        val local = reopen().saveLocalDraft(id, first, "reviewed locally") {}
        assertEquals(local, reopen().saveAccountDraft(owner, id, first, "reviewed locally", client) {})
        val memory = reopen().getMemory(UUID.fromString(local.memoryId)) {}
        assertEquals("device", memory.sourceKind)
        assertEquals(identity.deviceId, memory.sourceId)
        assertEquals("reviewed locally", memory.content)
        expect(MemoryIssue.CONFLICT) { store.saveAccountDraft(owner, id, first, "another edit", client) {} }
        val second = generate()
        val results = coroutineScope {
            listOf(async { reopen().saveLocalDraft(id, second, "same final") {} },
                async { reopen().saveAccountDraft(owner, id, second, "same final", client) {} }).awaitAll()
        }
        assertEquals(results.first(), results.last())
        assertEquals(3, reopen().listLocalMemories(null, 10).items.size)
        val third = generate()
        store.correctMemory(note.memoryId, note.revision, "corrected source")
        expect(MemoryIssue.CONFLICT) { store.saveLocalDraft(id, third, "stale") {} }
        assertEquals(3, reopen().listLocalMemories(null, 10).items.size)
    }

    @Test
    fun reviewedDraftSurvivesLostReceiptAndCannotRecreateDeletedMemory() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("reference").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        store.createAccountTask(owner, id, "plan", listOf(SelectedVersion(source.memoryId, 1))) {}
        val initial = store.accountTask(owner, id) {}
        val draft = store.storeGeneratedDraft(owner, initial, "generated [1]") {}
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("ALTER TABLE task_drafts DROP COLUMN saved_memory_id")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '488d7e7f86dda1c804ef9a1d8fe13fef' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=6")
        val key = UUID.fromString(draft.draftId)
        val finalText = "edited fixture [1]"
        val payload = """{"task_id":"$id","content":"$finalText"}"""
        val body = request(key, "task.save", payload)
        val session = MemorySession(client) {}
        val api = MemoryApi(reopen(), owner)
        assertEquals(draft, reopen().accountTask(owner, id) {}.draft)
        assertEquals(400, MemoryApi(store).handle(body, session).status)
        assertEquals(404, MemoryApi(store, owner.copy(registration = UUID.randomUUID().toString())).handle(body, session).status)
        assertEquals(409, api.handle(request(UUID.randomUUID(), "task.save", payload), session).status)
        var writes = 0
        assertEquals(403, api.handle(body, MemorySession(client) {
            if (it == Scope.MEMORY_WRITE && ++writes == 3) throw AccessFailure(AccessError.REVOKED)
        }).status)
        assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
        assertNull(store.accountTask(owner, id) {}.draft?.savedMemoryId)
        executeFixtureSql("CREATE TRIGGER reject_draft_save BEFORE UPDATE ON task_drafts BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            assertEquals(503, api.handle(body, session).status)
            assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
        } finally { executeFixtureSql("DROP TRIGGER reject_draft_save") }
        // Discard the first response after commit, as if the connection was lost.
        api.handle(body, session)
        val savedId = checkNotNull(reopen().accountTask(owner, id) {}.draft?.savedMemoryId)
        val secondLogin = MemorySession(UUID.randomUUID()) {}
        val receipt = response(MemoryApi(reopen(), owner).handle(body, secondLogin)).getAsJsonObject("result")
        assertEquals(savedId, receipt.get("memory_id").asString)
        assertEquals(finalText, reopen().getMemory(UUID.fromString(savedId)) {}.content)
        assertEquals(2, store.listLocalMemories(null, 10).items.size)
        assertEquals(savedId, reopen().saveLocalDraft(id, key, finalText) {}.memoryId)
        assertEquals("client", store.getMemory(UUID.fromString(savedId)) {}.sourceKind)
        assertEquals(409, api.handle(request(key, "task.save", payload.replace(finalText, "different")), secondLogin).status)
        store.mutateMemory(client, prepare(MutationKind.DELETE), MemoryMutation.Delete(UUID.fromString(savedId))) {}
        assertEquals("deleted", response(api.handle(body, secondLogin)).getAsJsonObject("result").get("state").asString)
        assertTrue(reopen().saveLocalDraft(id, key, finalText) {}.deleted)
        now += RECEIPT_WINDOW_MS
        prepare(MutationKind.CREATE)
        assertEquals(410, api.handle(body, secondLogin).status)
        assertEquals(listOf(source), store.listLocalMemories(null, 10).items)
    }

    @Test
    fun reminderApprovalSurvivesMigrationAndStaleRetriesCannotReviveIt() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("fixture").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        val task = store.createAccountTask(owner, id, "check fixture", listOf(SelectedVersion(source.memoryId, 1))) {}
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("DROP TABLE task_reminders")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '5dbdf71b2d4850e9131accdfe71f2fe9' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=7")
        assertEquals(task, reopen().localTaskDetail(id.toString()).task)
        assertNull(reopen().nextReminder())
        val token = UUID.randomUUID()
        expect(MemoryIssue.CONFLICT) { store.setReminder(task, null, token, now) }
        val first = store.setReminder(task, null, token, now + 2_000)
        assertEquals(first, reopen().setReminder(task, null, token, first.dueAt))
        expect(MemoryIssue.CONFLICT) { store.setReminder(task, null, token, first.dueAt + 2) }
        val second = store.setReminder(task, first, UUID.randomUUID(), now + 4_000)
        expect(MemoryIssue.CONFLICT) { store.closeReminder(first) }
        expect(MemoryIssue.CONFLICT) { store.setReminder(task, null, token, first.dueAt) }
        now += 5_000
        assertEquals(ReminderSummary(task.taskId, task.currentInstruction, second.dueAt), reopen().nextReminder())
        store.closeReminder(second)
        val closed = checkNotNull(store.taskReminder(task.taskId))
        assertEquals(now, closed.closedAt)
        assertEquals(closed, store.setReminder(task, first, UUID.fromString(second.token), second.dueAt))
        assertNull(reopen().nextReminder())
        store.setReminder(task, closed, UUID.randomUUID(), now + 1_000)
        executeFixtureSql("CREATE TRIGGER reject_close BEFORE UPDATE ON task_reminders BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            expectStorageFailure { store.changeAccountTask(owner, id, 1, TaskChange.Cancel) {} }
            assertNull(store.accountTask(owner, id) {}.task.cancelledAt)
        } finally { executeFixtureSql("DROP TRIGGER reject_close") }
        store.changeAccountTask(owner, id, 1, TaskChange.Cancel) {}
        assertNull(store.nextReminder())
        assertEquals(now, store.taskReminder(task.taskId)?.closedAt)
        expect(MemoryIssue.CONFLICT) { store.setReminder(task, closed, UUID.randomUUID(), now + 2_000) }
    }

    @Test
    fun durableReminderDeliveryRechecksTheDeadlineAndCannotRepeat() = runBlocking {
        store.initialize()
        val memory = checkNotNull(store.save("fixture").latest)
        val task = store.createLocalTask(UUID.randomUUID(), "check", listOf(SelectedVersion(memory.memoryId, 1)))
        val reminder = store.setReminder(task, null, UUID.randomUUID(), now + 500)
        executeFixtureSql("DROP TABLE companion_memory")
        executeFixtureSql("DROP TABLE mail_handoffs")
        executeFixtureSql("DROP TABLE calendar_handoffs")
        executeFixtureSql("ALTER TABLE task_reminders DROP COLUMN notified_at")
        executeFixtureSql("UPDATE room_master_table SET identity_hash = '98d7ec53df6ca0d768dc246db87e2df4' WHERE id = 42")
        executeFixtureSql("PRAGMA user_version=8")
        val due = reminder.dueAt
        suspend fun dispatch() = reopen().dispatchDueReminder({ at, _ -> at }) { error("Unexpected delivery") }
        assertEquals(NoticePlan(due, false), dispatch())
        now = due
        assertEquals(NoticePlan(due, false), store.dispatchDueReminder({ _, t -> t + 60_000 }) { error("quiet hours") })
        var calls = 0
        assertEquals(NoticePlan(null, true), store.dispatchDueReminder({ at, _ -> at }) { calls++ })
        assertEquals(1, calls)
        assertEquals(NoticePlan(null, true), dispatch())
        store.closeReminder(reminder)
        assertEquals(NoticePlan(null, false), dispatch())
        assertEquals(1, calls)
    }

    @Test
    fun accountReminderChecksOwnerVersionScopeAndDuplicateRequests() = runBlocking {
        store.initialize()
        val source = checkNotNull(store.save("source").latest)
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val id = UUID.randomUUID()
        store.createAccountTask(owner, id, "review", listOf(SelectedVersion(source.memoryId, 1))) {}
        val api = MemoryApi(store, owner)
        val session = MemorySession(client) {}
        val token = UUID.randomUUID()
        val fields = """"task_id":"$id","expected_revision":1"""
        val payload = """{$fields,"due_at":${now + 5000}}"""
        val create = request(token, "task.reminder.set", payload)
        assertEquals(400, MemoryApi(store).handle(create, session).status)
        assertEquals(404, MemoryApi(store, owner.copy(origin = "https://other.invalid/")).handle(create, session).status)
        assertEquals(404, MemoryApi(store, owner.copy(registration = UUID.randomUUID().toString())).handle(create, session).status)
        for (scope in listOf(Scope.MEMORY_READ, Scope.MEMORY_WRITE)) {
            assertEquals(403, api.handle(create, MemorySession(client) { if (it == scope) throw AccessFailure(AccessError.REVOKED) }).status)
        }
        var checks = 0
        assertEquals(403, api.handle(create, MemorySession(client) {
            if (it == Scope.MEMORY_WRITE && ++checks == 3) throw AccessFailure(AccessError.REVOKED)
        }).status)
        assertNull(store.taskReminder(id.toString()))
        val result = response(api.handle(create, session)).getAsJsonObject("result")
        assertEquals(token.toString(), result.get("reminder_id").asString)
        assertEquals(result, response(api.handle(create, session)).getAsJsonObject("result"))
        assertEquals(409, api.handle(request(UUID.randomUUID(), "task.reminder.set", payload), session).status)
        val close = request(UUID.randomUUID(), "task.reminder.close", """{$fields,"reminder_id":"$token"}""")
        assertEquals(200, api.handle(close, session).status)
        assertEquals(200, api.handle(close, session).status)
        val retry = response(api.handle(create, session)).getAsJsonObject("result")
        assertEquals(now, retry.get("closed_at").asLong)
        val stale = """{$fields,"due_at":${now + 8000},"previous_id":"$token"}"""
        assertEquals(409, api.handle(request(UUID.randomUUID(), "task.reminder.set", stale), session).status)
        val replacement = stale.dropLast(1) + ""","previous_closed_at":$now}"""
        assertEquals(200, api.handle(request(UUID.randomUUID(), "task.reminder.set", replacement), session).status)
        assertEquals(409, api.handle(close, session).status)
        assertEquals(400, api.handle(request(token, "task.reminder.set", payload.dropLast(1) + ""","owner":"forged"}"""), session).status)
        store.changeAccountTask(owner, id, 1, TaskChange.Revise("revised requirement")) {}
        assertEquals(409, api.handle(create, session).status)
        val revoked = MemorySession(client) { if (it == Scope.MEMORY_READ) throw AccessFailure(AccessError.REVOKED) }
        val get = request(UUID.randomUUID(), "task.get", """{"task_id":"$id"}""")
        assertEquals(403, api.handle(get, revoked).status)

    }

    private fun reopen() = DeviceStore(context, directory, directory.name, clock = { now })

    private fun request(id: UUID, operation: String, payload: String): ByteArray =
        """{"protocol_version":1,"request_id":"$id","operation":"$operation","payload":$payload}""".toByteArray()

    private fun response(reply: MemoryReply) = JsonParser.parseString(reply.body.decodeToString()).asJsonObject

    private fun assertApiError(code: String, reply: MemoryReply) {
        assertEquals(503, reply.status)
        val body = response(reply)
        assertFalse(body.get("ok").asBoolean)
        assertFalse(body.has("result"))
        assertFalse(reply.body.decodeToString().contains("p0-06 synthetic rollback"))
        assertEquals(code, body.getAsJsonObject("error").get("code").asString)
    }
    private suspend fun prepare(kind: MutationKind): UUID =
        UUID.fromString(store.prepareMutation(client, kind, authorize).requestId)

    private suspend fun expect(issue: MemoryIssue, action: suspend () -> Unit) {
        try {
            action()
            throw AssertionError("Expected failure: $issue")
        } catch (failure: MemoryFailure) {
            assertEquals(issue, failure.issue)
        }
    }

    @Test
    fun deviceStatusEndpointRequiresAccountOwnerReadScopeAndEmptyPayload() = runBlocking {
        val owner = AccountTaskOwner("https://accounts.invalid/", UUID.randomUUID().toString())
        val expected = com.google.gson.JsonObject().apply {
            addProperty("sampled_at", 1_760_000_000_000L)
        }
        val api = MemoryApi(store, owner, deviceStatusProvider = { expected })
        val session = MemorySession(client) {}
        val valid = request(UUID.randomUUID(), "device.status", "{}")

        val okReply = response(api.handle(valid, session))
        assertEquals(expected, okReply.getAsJsonObject("result"))

        // Rejects LAN pairing / missing provider / non-empty payload / revoked device:read scope.
        assertEquals(400, MemoryApi(store, deviceStatusProvider = { expected }).handle(valid, session).status)
        assertEquals(400, MemoryApi(store, owner).handle(valid, session).status)
        assertEquals(400, api.handle(request(UUID.randomUUID(), "device.status", """{"extra":1}"""), session).status)
        var checks = 0
        assertEquals(
            403,
            api.handle(
                valid,
                MemorySession(client) { if (it == Scope.DEVICE_READ && ++checks == 2) throw AccessFailure(AccessError.REVOKED) },
            ).status,
        )
    }

    private suspend fun expectStorageFailure(action: suspend () -> Unit) {
        try {
            action()
            throw AssertionError("Expected storage failure")
        } catch (failure: StoreFailure) {
            assertEquals(StoreIssue.STORAGE_UNAVAILABLE, failure.issue)
        }
    }

    private fun receiptFailure(enabled: Boolean) {
        val sql = if (enabled) {
            "CREATE TRIGGER reject_receipt BEFORE UPDATE ON request_receipts BEGIN SELECT RAISE(ABORT, 'fixture'); END"
        } else "DROP TRIGGER reject_receipt"
        executeFixtureSql(sql)
    }

    private fun executeFixtureSql(sql: String) {
        withKey { key ->
            encryptedDriver(key).open(store.databaseFile.path).use { it.execSQL(sql) }
        }
    }

    private fun withKey(action: (ByteArray) -> Unit) {
        val record = checkNotNull(store.journal.read())
        val key = store.journal.unwrap(record, keys.wrappingKey(), keys.publicKeyId())
        try {
            action(key)
        } finally {
            key.fill(0)
        }
    }

    private class AuthorizationLost : Exception()
}
