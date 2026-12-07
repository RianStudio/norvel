package app.rianstudio.norvel.core.tasks

internal const val SAVED_MEMORY_DELETED = "曾存为记忆，记忆已删除"

internal fun taskSummaryLabel(status: String?): String? = when (status) {
    "cancelled" -> "已取消"
    "source_changed" -> "所选来源已变化"
    "saved_deleted" -> SAVED_MEMORY_DELETED
    "saved" -> "草稿已存为记忆"
    "draft_ready" -> "草稿待审阅"
    "no_draft" -> "尚无草稿"
    else -> null
}
