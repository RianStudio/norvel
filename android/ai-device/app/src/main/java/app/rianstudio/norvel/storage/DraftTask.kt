package app.rianstudio.norvel.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import java.util.UUID

internal const val MAX_TASK_SOURCES = 16

@Entity(tableName = "draft_tasks", indices = [Index("created_at", "task_id")])
internal data class DraftTask(
    @PrimaryKey @ColumnInfo(name = "task_id") val taskId: String,
    val instruction: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "cancelled_at") val cancelledAt: Long? = null,
    @ColumnInfo(name = "owner_origin") val ownerOrigin: String? = null,
    @ColumnInfo(name = "owner_registration") val ownerRegistration: String? = null,
    @ColumnInfo(name = "assigned_at") val assignedAt: Long? = null,
    @ColumnInfo(name = "revised_instruction") val revisedInstruction: String? = null,
    @ColumnInfo(name = "instruction_revision", defaultValue = "1") val instructionRevision: Int = 1,
)

internal val DraftTask.pageCursor: MemoryCursor get() = MemoryCursor(createdAt, UUID.fromString(taskId))
internal val DraftTask.currentInstruction: String get() = revisedInstruction ?: instruction

@Entity(
    tableName = "draft_task_sources",
    primaryKeys = ["task_id", "memory_id"],
    foreignKeys = [ForeignKey(entity = DraftTask::class, parentColumns = ["task_id"], childColumns = ["task_id"],
        onDelete = ForeignKey.CASCADE)],
)
internal data class DraftTaskSource(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "memory_id") val memoryId: String,
    val revision: Int,
)

@Entity(tableName = "task_drafts", foreignKeys = [
    ForeignKey(entity = DraftTask::class, parentColumns = ["task_id"], childColumns = ["task_id"], onDelete = ForeignKey.CASCADE)
])
internal data class TaskDraft(
    @PrimaryKey @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "draft_id") val draftId: String,
    val content: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "saved_memory_id") val savedMemoryId: String? = null,
)

internal data class SelectedVersion(val memoryId: String, val revision: Int)
internal data class SourceDetail(val memoryId: String, val revision: Int, val currentRevision: Int?, val content: String?)
internal sealed interface TaskChange {
    data object Cancel : TaskChange
    data class Revise(val instruction: String) : TaskChange
}

internal data class AccountTaskOwner(val origin: String, val registration: String)
internal data class TaskDetail(val task: DraftTask, val sources: List<SourceDetail>, val draft: TaskDraft? = null)

internal data class GenerationChoice(@Embedded val task: DraftTask, val draftId: String?, val savedMemoryId: String?, val sourceCount: Int) {
    fun matches(detail: TaskDetail) = task == detail.task && draftId == detail.draft?.draftId &&
        savedMemoryId == detail.draft?.savedMemoryId && sourceCount in 1..MAX_TASK_SOURCES &&
        detail.sources.size == sourceCount && detail.sources.all { it.content != null }
}

internal data class TaskSummary(
    @Embedded val task: DraftTask,
    val summaryStatus: String,
    val draftId: String?,
    val savedMemoryId: String?,
)

internal data class LocalTaskSummaryPage(val earlier: List<TaskSummary>, val page: List<TaskSummary>)

private const val TASK_MATCH = """(:query IS NULL OR t.task_id = lower(:query)
    OR instr(lower(coalesce(t.revised_instruction, t.instruction)), lower(:query)) > 0)"""

private const val TASK_SUMMARY = """SELECT t.*, d.draft_id AS draftId, d.saved_memory_id AS savedMemoryId,
    CASE WHEN t.cancelled_at IS NOT NULL THEN 'cancelled'
         WHEN EXISTS (SELECT 1 FROM draft_task_sources s LEFT JOIN memories m ON m.memory_id = s.memory_id
             WHERE s.task_id = t.task_id AND (m.revision IS NULL OR m.revision != s.revision)) THEN 'source_changed'
         WHEN d.saved_memory_id IS NOT NULL AND NOT EXISTS
             (SELECT 1 FROM memories saved WHERE saved.memory_id = d.saved_memory_id) THEN 'saved_deleted'
         WHEN d.saved_memory_id IS NOT NULL THEN 'saved'
         WHEN d.draft_id IS NOT NULL THEN 'draft_ready'
         ELSE 'no_draft' END AS summaryStatus
    FROM draft_tasks t LEFT JOIN task_drafts d ON d.task_id = t.task_id """

@Dao
internal interface DraftTaskDao {
    @Insert suspend fun insert(task: DraftTask)
    @Insert suspend fun insertSources(sources: List<DraftTaskSource>)

    @Query("SELECT * FROM draft_tasks WHERE task_id = :id")
    suspend fun get(id: String): DraftTask?

    @Query(TASK_SUMMARY + """WHERE (:created IS NULL OR (t.created_at, t.task_id) < (:created, :id))
        AND $TASK_MATCH
        ORDER BY t.created_at DESC, t.task_id DESC LIMIT :limit""")
    suspend fun page(created: Long?, id: String?, limit: Int, query: String?): List<TaskSummary>

    @Query(TASK_SUMMARY + """WHERE (t.created_at, t.task_id) >= (:created, :id)
        AND $TASK_MATCH
        ORDER BY t.created_at DESC, t.task_id DESC""")
    suspend fun through(created: Long, id: String, query: String?): List<TaskSummary>

    @Query("""SELECT s.memory_id AS memoryId, s.revision, m.revision AS currentRevision,
        CASE WHEN m.revision = s.revision THEN m.content END AS content FROM draft_task_sources s
        LEFT JOIN memories m ON m.memory_id = s.memory_id WHERE s.task_id = :id ORDER BY s.memory_id""")
    suspend fun sources(id: String): List<SourceDetail>

    @Query(TASK_SUMMARY + """WHERE t.owner_origin = :origin AND t.owner_registration = :registration
        AND $TASK_MATCH
        AND (:created IS NULL OR (t.created_at, t.task_id) < (:created, :id))
        ORDER BY t.created_at DESC, t.task_id DESC LIMIT :limit""")
    suspend fun assigned(origin: String, registration: String, created: Long?, id: String?, limit: Int, query: String?): List<TaskSummary>

    @Query("""SELECT t.*, d.draft_id AS draftId, d.saved_memory_id AS savedMemoryId,
        (SELECT count(*) FROM draft_task_sources s WHERE s.task_id = t.task_id) AS sourceCount FROM draft_tasks t
        LEFT JOIN task_drafts d ON d.task_id = t.task_id
        WHERE t.owner_origin = :origin AND t.owner_registration = :registration AND t.cancelled_at IS NULL
          AND $TASK_MATCH
          AND EXISTS (SELECT 1 FROM draft_task_sources s WHERE s.task_id = t.task_id)
          AND NOT EXISTS (SELECT 1 FROM draft_task_sources s LEFT JOIN memories m ON m.memory_id = s.memory_id
            WHERE s.task_id = t.task_id AND (m.revision IS NULL OR m.revision != s.revision))
          AND (:created IS NULL OR (t.created_at, t.task_id) < (:created, :id))
        ORDER BY t.created_at DESC, t.task_id DESC LIMIT :limit""")
    suspend fun generationChoices(origin: String, registration: String, created: Long?, id: String?, limit: Int, query: String?): List<GenerationChoice>

    @Query("SELECT * FROM draft_tasks WHERE task_id = :id AND owner_origin = :origin AND owner_registration = :registration")
    suspend fun assignedTask(origin: String, registration: String, id: String): DraftTask?

    @Query("SELECT * FROM task_drafts WHERE task_id = :id")
    suspend fun draft(id: String): TaskDraft?

    @Insert suspend fun insertDraft(draft: TaskDraft)

    @Query("UPDATE task_drafts SET saved_memory_id = :memory WHERE task_id = :task AND draft_id = :draft AND saved_memory_id IS NULL")
    suspend fun markSaved(task: String, draft: String, memory: String): Int

    @Query("DELETE FROM task_drafts WHERE task_id = :id")
    suspend fun discardDraft(id: String)

    @Query("DELETE FROM task_drafts WHERE task_id IN (SELECT task_id FROM draft_task_sources WHERE memory_id = :id)")
    suspend fun discardDraftsUsing(id: String)

    @Query("SELECT revision FROM memories WHERE memory_id = :id")
    suspend fun currentRevision(id: String): Int?

    @Query("""SELECT * FROM draft_tasks WHERE owner_registration IS NULL
        AND (:created IS NULL OR (created_at, task_id) < (:created, :id))
        ORDER BY created_at DESC, task_id DESC LIMIT :limit""")
    suspend fun unassigned(created: Long?, id: String?, limit: Int): List<DraftTask>

    @Query("""UPDATE draft_tasks SET owner_origin = :origin, owner_registration = :registration, assigned_at = :now
        WHERE task_id = :id AND owner_registration IS NULL AND owner_origin IS NULL""")
    suspend fun assign(id: String, origin: String, registration: String, now: Long): Int

    @Query("""UPDATE draft_tasks SET revised_instruction = :text, instruction_revision = instruction_revision + 1
        WHERE task_id = :id AND instruction_revision = :expected AND cancelled_at IS NULL""")
    suspend fun revise(id: String, text: String, expected: Int): Int

    @Query("UPDATE draft_tasks SET cancelled_at = :time WHERE task_id = :id AND cancelled_at IS NULL")
    suspend fun cancel(id: String, time: Long)
}
