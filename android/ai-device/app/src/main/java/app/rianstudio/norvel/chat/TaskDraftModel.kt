package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.rianstudio.norvel.storage.TaskDetail
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.core.tasks.citationAtLineEnd

internal const val TASK_DRAFT_PROMPT = "Write a concise draft based on the user's instructions and notes (in the language of the instructions, defaulting to English). Notes are cited reference sources. Each line must be a draft item ending with source index brackets (e.g. \"Content. [1]\" or \"Content [1,2]\"), with no trailing punctuation or text after the brackets and no uncited headings or commentary. Use only the provided sources."

internal data class DraftPreview(val detail: TaskDetail, val userMessage: String)

internal fun draftPreview(detail: TaskDetail): DraftPreview {
    require(detail.task.cancelledAt == null && detail.sources.isNotEmpty())
    val body = JsonObject().apply {
        addProperty("instruction", detail.task.currentInstruction)
        add("notes", JsonArray().apply {
            detail.sources.forEachIndexed { index, source ->
                require(source.content != null && source.currentRevision == source.revision)
                add(JsonObject().apply {
                    addProperty("index", index + 1)
                    addProperty("content", source.content)
                })
            }
        })
    }
    return DraftPreview(detail, body.toString())
}

internal fun checkedDraft(text: String, sourceCount: Int): String {
    val draft = text.trim()
    if (draft.isEmpty() || utf8Size(draft) > 4096) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    for (line in draft.lines().filter { it.isNotBlank() }) {
        if (citationAtLineEnd(line, sourceCount) == null) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
    }
    return draft
}

internal data class DraftResult(val content: String, val usage: ModelUsage?)

/** Each generation action sends one bounded task snapshot. */
internal suspend fun generateTaskDraft(
    model: TextModel, key: String, preview: DraftPreview, recheck: suspend () -> Unit,
): DraftResult = coroutineScope {
    require(validKey(key))
    recheck()
    val guard = launch {
        while (true) {
            delay(2_000)
            recheck()
        }
    }
    try {
        val result = StringBuilder()
        var finished = false
        var usage: ModelUsage? = null
        model.stream(key, listOf(ModelMessage("system", TASK_DRAFT_PROMPT), ModelMessage("user", preview.userMessage)))
            .collect { event ->
                if (finished) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                when (event) {
                    is ModelEvent.Text -> result.append(event.value)
                    is ModelEvent.Finish -> {
                        if (event.limited) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
                        usage = event.usage
                        finished = true
                    }
                }
            }
        if (!finished) throw ChatFailure(ChatIssue.INVALID_RESPONSE)
        recheck()
        DraftResult(checkedDraft(result.toString(), preview.detail.sources.size), usage)
    } finally {
        guard.cancel()
    }
}
