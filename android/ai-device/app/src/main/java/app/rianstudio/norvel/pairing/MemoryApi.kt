package app.rianstudio.norvel.pairing

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.time.DateTimeException
import java.time.ZoneId
import java.util.UUID
import app.rianstudio.norvel.chat.FollowUpFailure
import app.rianstudio.norvel.chat.ChatFailure
import app.rianstudio.norvel.chat.CompanionModel
import app.rianstudio.norvel.chat.ModelImage
import app.rianstudio.norvel.chat.TaskDraftRuns
import app.rianstudio.norvel.storage.TaskReminder
import app.rianstudio.norvel.storage.ReminderVersion
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.MAX_TASK_SOURCES
import app.rianstudio.norvel.storage.ReminderCursor
import app.rianstudio.norvel.storage.SelectedVersion
import app.rianstudio.norvel.storage.TaskChange
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.storage.DraftTask
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.MAX_MEMORY_PAGE
import app.rianstudio.norvel.storage.Memory
import app.rianstudio.norvel.storage.MemoryCursor
import app.rianstudio.norvel.storage.MemoryFailure
import app.rianstudio.norvel.storage.MemoryIssue
import app.rianstudio.norvel.storage.MemoryMutation
import app.rianstudio.norvel.storage.MutationResult
import app.rianstudio.norvel.storage.MutationKind
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.StoreIssue

internal const val MEMORY_PATH = "/api/v1/memory"
internal const val MAX_REQUEST_BYTES = 16 * 1024
internal const val MAX_ACCOUNT_REQUEST_BYTES = 512 * 1024

internal class MemoryReply(val status: Int, val body: ByteArray)

internal class MemorySession(val clientId: UUID, val requireScope: (Scope) -> Unit) {
    fun authorization(scope: Scope): () -> Unit {
        requireScope(scope)
        return { requireScope(scope) }
    }
}

internal fun interface MemoryEndpoint {
    suspend fun handle(body: ByteArray, session: MemorySession): MemoryReply
}

private class InvalidRequest : Exception()

internal class MemoryApi(private val store: DeviceStore, private val taskOwner: AccountTaskOwner? = null,
    private val followUp: CompanionModel? = null, private val publish: ((String) -> Unit)? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val deviceStatusProvider: (suspend () -> JsonObject)? = null) : MemoryEndpoint {
    override suspend fun handle(body: ByteArray, session: MemorySession): MemoryReply {
        session.requireScope(Scope.DEVICE_READ)
        var requestId: UUID? = null
        try {
            val request = parseMemoryRequest(body, if (taskOwner != null) MAX_ACCOUNT_REQUEST_BYTES else MAX_REQUEST_BYTES)
            request.requireFields("protocol_version", "request_id", "operation", "payload")
            requestId = request.uuid("request_id")
            if (request.number("protocol_version") != 1L) return reply(requestId, 400, error = "UNSUPPORTED_VERSION")
            val payload = request.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: throw InvalidRequest()
            val operation = request.text("operation")
            val result = when (operation) {
                "conversation.get", "conversation.send", "conversation.summary.update", "conversation.compress" -> {
                    val owner = taskOwner ?: return reply(requestId, 403, error = "FORBIDDEN")
                    val read = session.authorization(Scope.MEMORY_READ)
                    when (operation) {
                        "conversation.get" -> {
                            payload.requireFields()
                            app.rianstudio.norvel.chat.CompanionDialogue(store, owner, followUp, read, clock = clock, zone = ZoneId::systemDefault).read().toJson()
                        }
                        "conversation.send" -> {
                            val allowed = buildSet {
                                add("revision")
                                add("question")
                                if (payload.has("sources")) add("sources")
                                if (payload.has("time_zone")) add("time_zone")
                                if (payload.has("image")) add("image")
                            }
                            if (payload.keySet() != allowed) throw InvalidRequest()
                            val references = if (payload.has("sources")) {
                                payload.selectedVersions(allowEmpty = true)
                            } else {
                                emptyList()
                            }
                            val requestZone = payload.optionalTimeZone()
                            val image = payload.optionalImage()
                            val write = session.authorization(Scope.MEMORY_WRITE)
                            val conversation = app.rianstudio.norvel.chat.CompanionDialogue(store, owner, followUp, verify = { read(); write() }, clock = clock, zone = { requestZone })
                            conversation.send(
                                requestId,
                                payload.number("revision"),
                                payload.text("question"),
                                publish,
                                references,
                                image,
                            ).toJson()
                        }
                        "conversation.compress" -> {
                            val allowed = if (payload.has("time_zone")) setOf("revision", "time_zone") else setOf("revision")
                            if (payload.keySet() != allowed) throw InvalidRequest()
                            val requestZone = payload.optionalTimeZone()
                            val write = session.authorization(Scope.MEMORY_WRITE)
                            val conversation = app.rianstudio.norvel.chat.CompanionDialogue(store, owner, followUp, verify = { read(); write() }, clock = clock, zone = { requestZone })
                            conversation.compress(payload.number("revision")).toJson()
                        }
                        else -> {
                            payload.requireFields("revision", "summary")
                            val write = session.authorization(Scope.MEMORY_WRITE)
                            val conversation = app.rianstudio.norvel.chat.CompanionDialogue(store, owner, followUp, verify = { read(); write() }, clock = clock, zone = ZoneId::systemDefault)
                            conversation.updateSummary(payload.number("revision"), payload.text("summary")).toJson()
                        }
                    }
                }
                "task.generation.stop" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    payload.requireFields("task_id", "run_id")
                    val task = payload.uuid("task_id")
                    val run = payload.uuid("run_id")
                    val read = session.authorization(Scope.MEMORY_READ)
                    val write = session.authorization(Scope.MEMORY_WRITE)
                    val requested = store.stopAccountGeneration(owner, task, { read(); write() }) {
                        TaskDraftRuns.requestStop(owner, it, run)
                    }
                    JsonObject().apply {
                        addProperty("run_id", run.toString())
                        addProperty("status", if (requested) "stop_requested" else "inactive")
                    }
                }
                "task.reminder.list" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    listReminders(owner, payload, session.authorization(Scope.MEMORY_READ))
                }
                "task.reminder.set", "task.reminder.close" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    changeReminder(owner, operation, requestId, payload, session).toJson()
                }
                "task.save" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    payload.requireFields("task_id", "content")
                    val read = session.authorization(Scope.MEMORY_READ)
                    val write = session.authorization(Scope.MEMORY_WRITE)
                    store.saveAccountDraft(owner, payload.uuid("task_id"), requestId, payload.text("content"), session.clientId) {
                        read()
                        write()
                    }.toJson()
                }
                "task.create" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    payload.requireFields("task_id", "instruction", "sources")
                    val read = session.authorization(Scope.MEMORY_READ)
                    val write = session.authorization(Scope.MEMORY_WRITE)
                    store.createAccountTask(owner, payload.uuid("task_id"), payload.text("instruction"),
                        payload.selectedVersions()) { read(); write() }.toJson()
                }
                "task.revise", "task.cancel" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    val verify = session.authorization(Scope.MEMORY_WRITE)
                    val change = if (operation == "task.cancel") {
                        payload.requireFields("task_id", "expected_revision")
                        TaskChange.Cancel
                    } else {
                        payload.requireFields("task_id", "expected_revision", "instruction")
                        TaskChange.Revise(payload.text("instruction"))
                    }
                    val revision = payload.number("expected_revision")
                    if (revision !in 1..Int.MAX_VALUE) throw InvalidRequest()
                    store.changeAccountTask(owner, payload.uuid("task_id"), revision.toInt(), change, verify).toJson()
                }
                "task.source.search" -> {
                    if (taskOwner == null) return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    searchTaskSources(payload, session.authorization(Scope.MEMORY_READ))
                }
                "task.list", "task.get" -> {
                    val owner = taskOwner ?: return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    val verify = session.authorization(Scope.MEMORY_READ)
                    if (operation == "task.list") listTasks(owner, payload, verify) else {
                        payload.requireFields("task_id")
                        val snapshot = store.accountTaskSnapshot(owner, payload.uuid("task_id"), verify)
                        val detail = snapshot.detail
                        detail.task.toJson().apply {
                            add("reminder", snapshot.reminder?.toJson() ?: JsonNull.INSTANCE)
                            addProperty("followup_enabled", false)
                            val progress = TaskDraftRuns.describe(owner, detail)
                            addProperty("progress", progress.state)
                            progress.runId?.let { addProperty("run_id", it.toString()) }
                            add("draft", detail.draft?.let { draft -> JsonObject().apply {
                                addProperty("draft_id", draft.draftId)
                                addProperty("saved_memory_id", draft.savedMemoryId)
                                if (snapshot.savedMemoryDeleted) addProperty("saved_memory_deleted", true)
                                addProperty("content", draft.content)
                            } } ?: JsonNull.INSTANCE)
                            add("sources", JsonArray().apply {
                                detail.sources.forEach { source ->
                                    add(JsonObject().apply {
                                        addProperty("memory_id", source.memoryId)
                                        addProperty("revision", source.revision)
                                        addProperty("current_revision", source.currentRevision)
                                        addProperty("content", source.content)
                                    })
                                }
                            })
                        }
                    }
                }
                "memory.prepare" -> prepare(payload, session)
                "memory.create", "memory.delete" -> mutate(operation, payload, requestId, session)
                "memory.get" -> {
                    payload.requireFields("memory_id")
                    store.getMemory(payload.uuid("memory_id"), session.authorization(Scope.MEMORY_READ)).toJson()
                }
                "memory.list" -> list(payload, session.authorization(Scope.MEMORY_READ))
                "device.status" -> {
                    if (taskOwner == null || deviceStatusProvider == null) {
                        return reply(requestId, 400, error = "UNKNOWN_OPERATION")
                    }
                    payload.requireFields()
                    session.requireScope(Scope.DEVICE_READ)
                    deviceStatusProvider.invoke()
                }
                else -> return reply(requestId, 400, error = "UNKNOWN_OPERATION")
            }
            return reply(requestId, 200, result)
        } catch (failure: FollowUpFailure) {
            return reply(requestId, when (failure.code) {
                "INVALID_REQUEST", "REFERENCE_TOO_LARGE" -> 400
                "FOLLOWUP_DISABLED" -> 403
                "PREVIEW_LIMIT" -> 429
                "MODEL_TIMEOUT" -> 504
                "MODEL_INCOMPLETE" -> 502
                else -> 409
            }, error = failure.code)
        } catch (failure: ChatFailure) {
            return reply(
                requestId,
                502,
                error = "MODEL_" + failure.issue.name,
                retryAfterSeconds = failure.retryAfterSeconds,
            )
        } catch (_: InvalidRequest) {
            return reply(requestId, 400, error = "INVALID_REQUEST")
        } catch (failure: AccessFailure) {
            return reply(requestId, failure.error.status, error = failure.error.name)
        } catch (failure: MemoryFailure) {
            val status = when (failure.issue) {
                MemoryIssue.NOT_FOUND -> 404
                MemoryIssue.REQUEST_EXPIRED -> 410
                MemoryIssue.CONFLICT -> 409
                MemoryIssue.RECEIPT_LIMIT -> 429
            }
            return reply(requestId, status, error = failure.issue.name)
        } catch (failure: StoreFailure) {
            val (status, code) = when (failure.issue) {
                StoreIssue.INVALID_TEXT -> 400 to "INVALID_REQUEST"
                StoreIssue.LOCKED -> 423 to "DEVICE_LOCKED"
                StoreIssue.KEY_UNAVAILABLE -> 503 to "KEY_UNAVAILABLE"
                StoreIssue.STORAGE_UNAVAILABLE -> 503 to "STORAGE_UNAVAILABLE"
            }
            return reply(requestId, status, error = code)
        }
    }

    private suspend fun changeReminder(
        owner: AccountTaskOwner, operation: String, requestId: UUID, payload: JsonObject, session: MemorySession,
    ): TaskReminder {
        val read = session.authorization(Scope.MEMORY_READ)
        val write = session.authorization(Scope.MEMORY_WRITE)
        val revision = payload.number("expected_revision")
        if (revision !in 1..Int.MAX_VALUE.toLong()) throw InvalidRequest()
        var due: Long? = null
        var previous: ReminderVersion? = null
        val token = if (operation == "task.reminder.close") {
            payload.requireFields("task_id", "expected_revision", "reminder_id")
            payload.uuid("reminder_id")
        } else {
            val fields = mutableListOf("task_id", "expected_revision", "due_at")
            if (payload.has("previous_id")) {
                fields.add("previous_id")
                val closed = if (payload.has("previous_closed_at")) {
                    fields.add("previous_closed_at")
                    payload.number("previous_closed_at").also { if (it <= 0) throw InvalidRequest() }
                } else null
                previous = ReminderVersion(payload.uuid("previous_id").toString(), closed)
            }
            payload.requireFields(*fields.toTypedArray())
            due = payload.number("due_at").also { if (it <= 0) throw InvalidRequest() }
            requestId
        }
        return store.changeAccountReminder(owner, payload.uuid("task_id"), revision.toInt(), token, due, previous) {
            read()
            write()
        }
    }

    private suspend fun prepare(payload: JsonObject, session: MemorySession): JsonObject {
        payload.requireFields("operation")
        val kind = MutationKind.entries.firstOrNull { it.operation == payload.text("operation") } ?: throw InvalidRequest()
        val ticket = store.prepareMutation(session.clientId, kind, session.authorization(kind.scope()))
        return JsonObject().apply {
            addProperty("mutation_request_id", ticket.requestId)
            addProperty("expires_at", ticket.expiresAt)
        }
    }

    private suspend fun mutate(
        operation: String,
        payload: JsonObject,
        requestId: UUID,
        session: MemorySession,
    ): JsonObject {
        val mutation = when (operation) {
            "memory.create" -> {
                payload.requireFields("content")
                MemoryMutation.Create(payload.text("content"))
            }
            else -> {
                payload.requireFields("memory_id")
                MemoryMutation.Delete(payload.uuid("memory_id"))
            }
        }
        val result = store.mutateMemory(session.clientId, requestId, mutation, session.authorization(mutation.kind.scope()))
        return result.toJson()
    }

    private suspend fun list(payload: JsonObject, authorize: () -> Unit): JsonObject {
        val fields = if (taskOwner == null) setOf("cursor", "limit") else setOf("cursor", "limit", "query")
        if (!fields.containsAll(payload.keySet())) throw InvalidRequest()
        val query = if (payload.has("query")) payload.text("query").also { if (it.isBlank()) throw InvalidRequest() } else ""
        val limit = if (payload.has("limit")) payload.number("limit") else 20L
        if (limit !in 1L..MAX_MEMORY_PAGE.toLong()) throw InvalidRequest()
        val cursor = cursor(payload)
        val page = store.listMemories(cursor, limit.toInt(), authorize, query)
        return JsonObject().apply {
            if (taskOwner != null) {
                addProperty("supports_search", true)
                addProperty("supports_source_search", true)
            }
            add("items", JsonArray().apply { page.items.forEach { add(it.toJson()) } })
            val next = page.next
            if (next == null) add("next_cursor", JsonNull.INSTANCE)
            else addProperty("next_cursor", "${next.createdAt}:${next.id}")
        }
    }

    private suspend fun searchTaskSources(payload: JsonObject, authorize: () -> Unit): JsonObject {
        if (!setOf("query", "offset", "limit").containsAll(payload.keySet())) throw InvalidRequest()
        val query = if (payload.has("query")) payload.text("query").also { if (it.isBlank()) throw InvalidRequest() } else ""
        val offset = if (payload.has("offset")) payload.number("offset").also {
            if (it !in 0L..(Int.MAX_VALUE - MAX_MEMORY_PAGE).toLong()) throw InvalidRequest()
        }.toInt() else 0
        val limit = if (payload.has("limit")) payload.number("limit").also {
            if (it !in 1L..MAX_MEMORY_PAGE.toLong()) throw InvalidRequest()
        }.toInt() else 10
        val rows = store.accountTaskSources(query, offset, limit + 1, authorize)
        val page = rows.take(limit)
        val nextOffset = if (rows.size > limit) offset + page.size else null
        return JsonObject().apply {
            add("items", JsonArray().apply {
                page.forEach { row ->
                    add(JsonObject().apply {
                        addProperty("memory_id", row.memoryId)
                        addProperty("revision", row.revision)
                        addProperty("excerpt", row.excerpt)
                        addProperty("related", row.related)
                    })
                }
            })
            if (nextOffset == null) add("next_offset", JsonNull.INSTANCE)
            else addProperty("next_offset", nextOffset)
        }
    }

    private fun cursor(payload: JsonObject): MemoryCursor? {
        return if (payload.has("cursor")) {
            val value = payload.text("cursor")
            val time = value.substringBefore(':').toLongOrNull() ?: throw InvalidRequest()
            if (time <= 0L) throw InvalidRequest()
            MemoryCursor(time, canonicalUuid(value.substringAfter(':', "")))
        } else null
    }

    private suspend fun listReminders(owner: AccountTaskOwner, payload: JsonObject, verify: () -> Unit): JsonObject {
        if (payload.keySet().any { it != "cursor" }) throw InvalidRequest()
        val after = cursor(payload)?.let { ReminderCursor(it.createdAt, it.id.toString()) }
        val rows = store.accountActiveReminders(owner, after, 11, verify)
        val page = rows.take(10)
        return JsonObject().apply {
            add("items", JsonArray().apply {
                page.forEach { row -> add(JsonObject().apply {
                    addProperty("task_id", row.taskId)
                    addProperty("instruction", row.instruction)
                    addProperty("due_at", row.dueAt)
                }) }
            })
            val next = page.lastOrNull()?.takeIf { rows.size > page.size }
            addProperty("next_cursor", next?.let { "${it.dueAt}:${it.taskId}" })
        }
    }

    private suspend fun listTasks(owner: AccountTaskOwner, payload: JsonObject, verify: () -> Unit): JsonObject {
        if (payload.keySet().any { it != "cursor" && it != "query" }) throw InvalidRequest()
        val query = if (payload.has("query")) payload.text("query").also { if (it.isBlank()) throw InvalidRequest() } else ""
        val rows = store.accountTasks(owner, cursor(payload), 11, query, verify)
        val page = rows.take(10)
        return JsonObject().apply {
            addProperty("supports_reminder_list", true)
            addProperty("supports_search", true)
            addProperty("supports_task_id_search", true)
            add("items", JsonArray().apply { page.forEach { row ->
                add(row.task.toJson().apply {
                    if (TaskDraftRuns.isGenerating(owner, row)) addProperty("generating", true)
                    if (row.summaryStatus == "saved_deleted") {
                        addProperty("summary_status", "saved")
                        addProperty("saved_memory_deleted", true)
                    } else addProperty("summary_status", row.summaryStatus)
                })
            } })
            val next = if (rows.size > page.size) page.last().task else null
            addProperty("next_cursor", next?.let { "${it.createdAt}:${it.taskId}" })
        }
    }

    private fun MutationKind.scope(): Scope = when (this) {
        MutationKind.CREATE -> Scope.MEMORY_WRITE
        MutationKind.DELETE -> Scope.MEMORY_DELETE
    }
}

private fun DraftTask.toJson() = JsonObject().apply {
    addProperty("task_id", taskId)
    addProperty("instruction", currentInstruction)
    addProperty("instruction_revision", instructionRevision)
    addProperty("state", if (cancelledAt == null) "pending" else "cancelled")
}

private fun Memory.toJson() = JsonObject().apply {
    addProperty("memory_id", memoryId)
    addProperty("content", content)
    addProperty("source_kind", sourceKind)
    addProperty("source_id", sourceId)
    addProperty("created_at", createdAt)
    addProperty("updated_at", updatedAt)
    addProperty("revision", revision)
}

private fun reply(
    id: UUID?,
    status: Int,
    result: JsonObject? = null,
    error: String? = null,
    retryAfterSeconds: Int? = null,
): MemoryReply {
    val response = JsonObject().apply {
        addProperty("protocol_version", 1)
        if (id != null) addProperty("request_id", id.toString())
        addProperty("ok", error == null)
        if (error == null) {
            add("result", result)
        } else {
            add("error", JsonObject().apply {
                addProperty("code", error)
                retryAfterSeconds?.takeIf { it in 1..86_400 }?.let { addProperty("retry_after_seconds", it) }
            })
        }
    }
    return MemoryReply(status, response.toString().toByteArray())
}

private fun parseMemoryRequest(body: ByteArray, limitBytes: Int = MAX_REQUEST_BYTES): JsonObject = try {
    if (body.size > limitBytes) throw InvalidRequest()
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString()
    JsonReader(StringReader(text)).use { reader ->
        reader.strictness = Strictness.STRICT
        val root = reader.readFields(0)
        if (reader.peek() != JsonToken.END_DOCUMENT) throw InvalidRequest()
        root
    }
} catch (_: IOException) {
    throw InvalidRequest()
} catch (_: IllegalStateException) {
    throw InvalidRequest()
}

private fun JsonReader.readFields(depth: Int): JsonObject {
    val fields = JsonObject()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        if (fields.has(name)) throw InvalidRequest()
        when (peek()) {
            JsonToken.STRING -> fields.addProperty(name, nextString())
            JsonToken.NUMBER -> fields.addProperty(name, nextString().toLongOrNull() ?: throw InvalidRequest())
            JsonToken.BEGIN_OBJECT -> {
                val allowedObject = (depth == 0 && name == "payload") || (depth == 1 && name == "image")
                if (!allowedObject) throw InvalidRequest()
                fields.add(name, readFields(depth + 1))
            }
            JsonToken.BEGIN_ARRAY -> {
                if (depth != 1 || name != "sources") throw InvalidRequest()
                val refs = JsonArray()
                beginArray()
                while (hasNext()) {
                    if (refs.size() >= MAX_TASK_SOURCES || peek() != JsonToken.BEGIN_OBJECT) throw InvalidRequest()
                    refs.add(readFields(2))
                }
                endArray()
                fields.add(name, refs)
            }
            else -> throw InvalidRequest()
        }
    }
    endObject()
    return fields
}

private fun JsonObject.requireFields(vararg names: String) {
    if (keySet() != names.toSet()) throw InvalidRequest()
}

private fun JsonObject.text(name: String): String =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: throw InvalidRequest()

private fun JsonObject.optionalTimeZone(defaultZone: () -> ZoneId = ZoneId::systemDefault): ZoneId {
    if (!has("time_zone")) return defaultZone()
    val raw = text("time_zone")
    if (raw.trim() != raw || raw.length !in 1..64) throw InvalidRequest()
    return try {
        ZoneId.of(raw)
    } catch (_: DateTimeException) {
        throw InvalidRequest()
    }
}

private fun JsonObject.optionalImage(): ModelImage? {
    if (!has("image")) return null
    val obj = get("image")?.takeIf { it.isJsonObject }?.asJsonObject ?: throw InvalidRequest()
    obj.requireFields("mime_type", "data")
    val mimeType = obj.text("mime_type")
    val data = obj.text("data")
    if (app.rianstudio.norvel.companion.validCompanionImagePayload(mimeType, data) == null) {
        throw InvalidRequest()
    }
    return ModelImage(mimeType, data)
}

private fun JsonObject.number(name: String): Long =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: throw InvalidRequest()

private fun JsonObject.uuid(name: String): UUID = canonicalUuid(text(name))

private fun canonicalUuid(text: String): UUID = try {
    UUID.fromString(text).also { if (it.toString() != text) throw InvalidRequest() }
} catch (_: IllegalArgumentException) {
    throw InvalidRequest()
}

private fun JsonObject.selectedVersions(allowEmpty: Boolean = false): List<SelectedVersion> {
    val rows = get("sources")?.takeIf { it.isJsonArray }?.asJsonArray ?: throw InvalidRequest()
    if (rows.size() > MAX_TASK_SOURCES || (!allowEmpty && rows.size() == 0)) throw InvalidRequest()
    val selected = rows.map {
        val item = it.takeIf { value -> value.isJsonObject }?.asJsonObject ?: throw InvalidRequest()
        item.requireFields("memory_id", "revision")
        val revision = item.number("revision")
        if (revision !in 1..Int.MAX_VALUE.toLong()) throw InvalidRequest()
        SelectedVersion(item.uuid("memory_id").toString(), revision.toInt())
    }
    if (selected.distinctBy { it.memoryId }.size != selected.size) throw InvalidRequest()
    return selected
}


private fun MutationResult.toJson() = JsonObject().apply {
    addProperty("memory_id", memoryId)
    addProperty("revision", revision)
    addProperty("committed_at", committedAt)
    addProperty("state", if (deleted) "deleted" else "present")
}


private fun TaskReminder.toJson() = JsonObject().apply {
    addProperty("reminder_id", token)
    addProperty("due_at", dueAt)
    addProperty("closed_at", closedAt)
}
