package app.rianstudio.norvel.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import app.rianstudio.norvel.storage.AccountTaskOwner
import app.rianstudio.norvel.storage.TaskSummary
import app.rianstudio.norvel.storage.TaskDetail
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class GenerationStopped : CancellationException("Generation stopped by the account holder")
internal data class DraftProgress(val state: String, val runId: UUID? = null)

/** Each foreground attempt owns its cancellation job. Committed drafts remain in the device store. */
internal object TaskDraftRuns {
    private data class Key(val owner: AccountTaskOwner, val taskId: String)
    private data class Attempt(val id: UUID, val detail: TaskDetail, val job: Job)
    private val running = ConcurrentHashMap<Key, Attempt>()

    suspend fun <T> run(owner: AccountTaskOwner, detail: TaskDetail, action: suspend () -> T): T = coroutineScope {
        val key = Key(owner, detail.task.taskId)
        val attempt = Attempt(UUID.randomUUID(), detail, currentCoroutineContext().job)
        check(running.putIfAbsent(key, attempt) == null)
        try { action() } finally { running.remove(key, attempt) }
    }

    fun requestStop(owner: AccountTaskOwner, detail: TaskDetail, run: UUID): Boolean {
        val attempt = running[Key(owner, detail.task.taskId)] ?: return false
        if (attempt.id != run || attempt.detail != detail || !attempt.job.isActive) return false
        attempt.job.cancel(GenerationStopped())
        return true
    }

    fun isGenerating(owner: AccountTaskOwner, row: TaskSummary): Boolean {
        if (row.task.cancelledAt != null || row.summaryStatus == "source_changed") return false
        val attempt = running[Key(owner, row.task.taskId)] ?: return false
        val snapshot = attempt.detail
        return snapshot.task == row.task && snapshot.draft?.draftId == row.draftId &&
            snapshot.draft?.savedMemoryId == row.savedMemoryId && attempt.job.isActive
    }

    fun describe(owner: AccountTaskOwner, detail: TaskDetail): DraftProgress {
        val attempt = running[Key(owner, detail.task.taskId)]
        return when {
            detail.task.cancelledAt != null -> DraftProgress("cancelled")
            detail.sources.any { it.content == null } -> DraftProgress("source_changed")
            attempt != null && attempt.detail == detail && attempt.job.isActive -> DraftProgress("generating", attempt.id)
            detail.draft?.savedMemoryId != null -> DraftProgress("saved")
            detail.draft != null -> DraftProgress("draft_ready")
            else -> DraftProgress("pending")
        }
    }
}
