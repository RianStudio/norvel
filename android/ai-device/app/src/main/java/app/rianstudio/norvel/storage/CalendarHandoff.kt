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

internal const val REVIEW_EVENT_TITLE = "Task Review"
internal const val REVIEW_EVENT_DURATION = 30 * 60_000L

@Entity(tableName = "calendar_handoffs", indices = [Index("task_id", "approved_at")], foreignKeys = [
    ForeignKey(entity = DraftTask::class, parentColumns = ["task_id"], childColumns = ["task_id"], onDelete = ForeignKey.CASCADE)
])
internal data class CalendarHandoff(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    val component: String,
    val signer: String,
    val title: String,
    val start: Long,
    val end: Long,
    @ColumnInfo(name = "approved_at") val approvedAt: Long,
    val outcome: String = "pending",
)

internal data class CalendarHistoryRow(@Embedded val receipt: CalendarHandoff, val position: Long)

@Dao
internal interface CalendarHandoffDao {
    @Insert suspend fun add(row: CalendarHandoff)
    @Query("SELECT * FROM calendar_handoffs WHERE id = :id")
    suspend fun get(id: String): CalendarHandoff?
    @Query("UPDATE calendar_handoffs SET outcome = :value WHERE id = :id AND outcome = 'pending'")
    suspend fun finish(id: String, value: String): Int
    @Query("SELECT * FROM calendar_handoffs WHERE task_id = :taskId ORDER BY rowid DESC LIMIT 1")
    suspend fun latest(taskId: String): CalendarHandoff?
    @Query("""SELECT *, rowid AS position FROM calendar_handoffs
        WHERE task_id = :taskId AND (:before IS NULL OR rowid < :before) ORDER BY rowid DESC LIMIT :limit""")
    suspend fun page(taskId: String, before: Long?, limit: Int): List<CalendarHistoryRow>
}
