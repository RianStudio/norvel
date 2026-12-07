package app.rianstudio.norvel.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

@Entity(tableName = "task_reminders", indices = [Index("closed_at", "due_at")], foreignKeys = [
    ForeignKey(entity = DraftTask::class, parentColumns = ["task_id"], childColumns = ["task_id"], onDelete = ForeignKey.CASCADE)
])
internal data class TaskReminder(
    @PrimaryKey @ColumnInfo(name = "task_id") val taskId: String,
    val token: String,
    @ColumnInfo(name = "due_at") val dueAt: Long,
    @ColumnInfo(name = "closed_at") val closedAt: Long?,
    @ColumnInfo(name = "notified_at") val notifiedAt: Long? = null,
)

internal data class ReminderCursor(val dueAt: Long, val taskId: String)
internal data class ReminderSummary(val taskId: String, val instruction: String, val dueAt: Long) {
    val cursor get() = ReminderCursor(dueAt, taskId)
}

private const val ACTIVE_REVIEWS = """SELECT t.task_id AS taskId,
    COALESCE(t.revised_instruction,t.instruction) AS instruction, r.due_at AS dueAt
    FROM task_reminders r JOIN draft_tasks t ON t.task_id = r.task_id
    WHERE r.closed_at IS NULL AND t.cancelled_at IS NULL """
private const val REVIEW_PAGE = """ AND (:afterDue IS NULL OR (r.due_at, r.task_id) > (:afterDue, :afterId))
    ORDER BY r.due_at, r.task_id LIMIT :limit"""

@Dao
internal interface ReminderDao {
    @Upsert suspend fun put(reminder: TaskReminder)

    @Query("SELECT * FROM task_reminders WHERE task_id = :id")
    suspend fun get(id: String): TaskReminder?

    @Query("UPDATE task_reminders SET closed_at = :at WHERE task_id = :id AND closed_at IS NULL")
    suspend fun close(id: String, at: Long)

    @Query("""SELECT r.* FROM task_reminders r JOIN draft_tasks t ON t.task_id = r.task_id
        WHERE r.closed_at IS NULL AND r.notified_at IS NULL AND t.cancelled_at IS NULL ORDER BY r.due_at, r.task_id LIMIT 1""")
    suspend fun nextNotice(): TaskReminder?

    @Query("UPDATE task_reminders SET notified_at = :now WHERE task_id = :id AND token = :token AND closed_at IS NULL AND notified_at IS NULL")
    suspend fun markNotified(id: String, token: String, now: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM task_reminders WHERE closed_at IS NULL AND notified_at IS NOT NULL)")
    suspend fun hasActiveNotice(): Boolean

    @Query("""SELECT r.token FROM task_reminders r JOIN draft_tasks t ON t.task_id = r.task_id
        WHERE t.owner_origin = :origin AND t.owner_registration = :owner AND t.cancelled_at IS NULL
        AND r.closed_at IS NULL AND r.due_at <= :now ORDER BY r.due_at DESC, r.task_id DESC LIMIT 1""")
    suspend fun latestDueToken(origin: String, owner: String, now: Long): String?

    @Query("""SELECT COUNT(*) FROM task_reminders r JOIN draft_tasks t ON t.task_id = r.task_id
        WHERE t.owner_origin = :origin AND t.owner_registration = :owner AND t.cancelled_at IS NULL
        AND r.closed_at IS NULL AND r.due_at <= :now""")
    suspend fun countDue(origin: String, owner: String, now: Long): Int

    @Query(ACTIVE_REVIEWS + REVIEW_PAGE)
    suspend fun page(afterDue: Long?, afterId: String?, limit: Int): List<ReminderSummary>

    @Query(ACTIVE_REVIEWS + " AND t.owner_origin = :origin AND t.owner_registration = :owner " + REVIEW_PAGE)
    suspend fun accountPage(origin: String, owner: String, afterDue: Long?, afterId: String?, limit: Int): List<ReminderSummary>
}

internal data class NoticePlan(val nextDue: Long?, val keepNotification: Boolean)

internal data class ReminderVersion(val token: String, val closedAt: Long?)
internal val TaskReminder.version: ReminderVersion get() = ReminderVersion(token, closedAt)
internal data class TaskSnapshot(val detail: TaskDetail, val reminder: TaskReminder?, val savedMemoryDeleted: Boolean)
