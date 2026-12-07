package app.rianstudio.norvel.client

import com.google.gson.JsonObject
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.MemoryAccess
import app.rianstudio.norvel.core.account.callDevice

internal class AccountMemoryCommands(
    private val api: AccountApi,
    private val keys: AccountMemoryKeys,
    val access: MemoryAccess,
) {
    // The account relay accepts one pending exchange for a device lease.
    private val exchange = Mutex()

    suspend fun list(cursor: String?, query: String = ""): MemoryPage {
        val result = call("memory.list", JsonObject().apply {
            addProperty("limit", 10)
            if (query.isNotEmpty()) addProperty("query", query)
            cursor?.let { addProperty("cursor", it) }
        })
        return memoryPage(result).also {
            require(cursor == null || it.next != cursor)
            require(query.isEmpty() || it.supportsSearch)
        }
    }

    suspend fun taskSources(query: String, offset: Int = 0, limit: Int = PAGE_SIZE): TaskSourcePage {
        require(offset >= 0 && limit in 1..PAGE_SIZE)
        val result = call("task.source.search", JsonObject().apply {
            addProperty("offset", offset)
            addProperty("limit", limit)
            if (query.isNotEmpty()) addProperty("query", query)
        })
        return taskSourcePage(result, offset, limit)
    }

    suspend fun get(id: String): MemoryRecord {
        val result = call("memory.get", JsonObject().apply { addProperty("memory_id", id) })
        return memoryRecord(result).also { require(it.id == id) }
    }

    suspend fun prepare(mutation: MemoryMutation): String {
        val result = call("memory.prepare", JsonObject().apply { addProperty("operation", mutation.operation) })
        val id = result.get("mutation_request_id").asString
        require(UUID.fromString(id).toString() == id && result.get("expires_at").asLong > 0)
        return id
    }

    suspend fun commit(mutation: MemoryMutation, id: String): MutationReceipt {
        return mutationReceipt(call(mutation.operation, mutation.payload(), id), mutation)
    }

    internal suspend fun call(operation: String, payload: JsonObject, id: String = UUID.randomUUID().toString(),
        onProgress: (suspend (String) -> Unit)? = null): JsonObject = exchange.withLock {
        val request = memoryRequestBody(id, operation, payload)
        val readTask = operation == "conversation.get" || operation == "task.get" ||
            operation == "task.list" || operation == "task.reminder.list" ||
            operation == "task.source.search" || operation == "device.status"
        val (status, bytes) = try { api.callDevice(access, keys, request, waitForDevice = readTask, onProgress = onProgress) }
            finally { request.fill(0) }
        try { envelope(status, bytes, id) } finally { bytes.fill(0) }
    }
}
