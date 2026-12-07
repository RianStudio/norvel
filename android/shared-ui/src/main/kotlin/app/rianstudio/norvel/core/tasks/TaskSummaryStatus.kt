package app.rianstudio.norvel.core.tasks

internal const val SAVED_MEMORY_DELETED = "Saved as memory, then deleted"

internal fun taskSummaryLabel(status: String?): String? = when (status) {
    "cancelled" -> "Cancelled"
    "source_changed" -> "Selected sources changed"
    "saved_deleted" -> SAVED_MEMORY_DELETED
    "saved" -> "Draft saved as memory"
    "draft_ready" -> "Draft ready for review"
    "no_draft" -> "No draft yet"
    else -> null
}
