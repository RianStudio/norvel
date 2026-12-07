package app.rianstudio.norvel.storage

import android.util.Patterns
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

internal const val MAIL_SUBJECT = "Task Draft"
internal fun validMailRecipient(address: String): Boolean =
    address.length in 3..254 && address.all { it.code in 33..126 } && Patterns.EMAIL_ADDRESS.matcher(address).matches()

internal fun validMailBody(body: String): Boolean = body.length <= MAX_MEMORY_BYTES && body.isNotBlank() &&
    '\u0000' !in body && Charsets.UTF_8.newEncoder().canEncode(body) && body.encodeToByteArray().size <= MAX_MEMORY_BYTES

@Entity(tableName = "mail_handoffs", indices = [Index("task_id")], foreignKeys = [
    ForeignKey(entity = DraftTask::class, parentColumns = ["task_id"], childColumns = ["task_id"], onDelete = ForeignKey.CASCADE)
])
internal data class MailHandoff(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "draft_id") val draftId: String,
    val address: String,
    val subject: String,
    @ColumnInfo(name = "body_digest") val bodyDigest: String,
    val component: String,
    val signer: String,
    @ColumnInfo(name = "approved_at") val approvedAt: Long,
    val outcome: String = "pending",
)

internal data class MailHistoryRow(@Embedded val receipt: MailHandoff, val position: Long)

@Dao
internal interface MailHandoffDao {
    @Insert suspend fun add(receipt: MailHandoff)
    @Query("SELECT * FROM mail_handoffs WHERE id = :id") suspend fun get(id: String): MailHandoff?
    @Query("SELECT * FROM mail_handoffs WHERE task_id = :task ORDER BY rowid DESC LIMIT 1")
    suspend fun latest(task: String): MailHandoff?
    @Query("""SELECT *, rowid AS position FROM mail_handoffs
        WHERE task_id = :task AND (:before IS NULL OR rowid < :before) ORDER BY rowid DESC LIMIT :limit""")
    suspend fun page(task: String, before: Long?, limit: Int): List<MailHistoryRow>
    @Query("UPDATE mail_handoffs SET outcome = :outcome WHERE id = :id AND outcome = 'pending'")
    suspend fun finish(id: String, outcome: String): Int
}
