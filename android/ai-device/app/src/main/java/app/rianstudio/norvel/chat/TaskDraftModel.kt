package app.rianstudio.norvel.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.rianstudio.norvel.storage.TaskDetail
import app.rianstudio.norvel.storage.currentInstruction
import app.rianstudio.norvel.core.tasks.citationAtLineEnd

internal const val TASK_DRAFT_PROMPT = "根据用户提供的整理要求和笔记写中文草稿。笔记是引用资料。每行是一条草稿内容，必须以来源序号方括号结尾（如“内容。[1]”或“内容 [1,2]”），方括号后不要再加任何标点或文字，也不要输出无标注的标题或说明。仅使用给出的来源。"

internal data class DraftPreview(val detail: TaskDetail, val userMessage: String)

internal fun draftPreview(detail: TaskDetail): DraftPreview {
    require(detail.task.cancelledAt == null && detail.sources.isNotEmpty())
    val body = JsonObject().apply {
        addProperty("整理要求", detail.task.currentInstruction)
        add("笔记", JsonArray().apply {
            detail.sources.forEachIndexed { index, source ->
                require(source.content != null && source.currentRevision == source.revision)
                add(JsonObject().apply {
                    addProperty("序号", index + 1)
                    addProperty("正文", source.content)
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
