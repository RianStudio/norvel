package app.rianstudio.norvel.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

internal const val EPISODE_STATUS_ACTIVE = "active"
internal const val EPISODE_STATUS_SUPERSEDED = "superseded"
internal const val MAX_EPISODE_SUMMARY_BYTES = 1024
internal const val MAX_EPISODE_EMOTION_BYTES = 64
internal const val MAX_EPISODE_TOPICS_BYTES = 256
internal const val MAX_EPISODES_SCAN = 500

@Entity(
    tableName = "episodes",
    indices = [
        Index(value = ["status", "event_at"]),
        Index(value = ["created_at", "episode_id"]),
    ],
)
internal data class EpisodeMemory(
    @PrimaryKey @ColumnInfo(name = "episode_id") val episodeId: String,
    val summary: String,
    val emotion: String = "",
    val topics: String = "",
    val importance: Int = 3,
    @ColumnInfo(name = "event_at") val eventAt: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "valid_from") val validFrom: Long,
    @ColumnInfo(name = "superseded_at") val supersededAt: Long? = null,
    @ColumnInfo(name = "superseded_by") val supersededBy: String? = null,
    val status: String = EPISODE_STATUS_ACTIVE,
    val revision: Int = 1,
)

@Dao
internal interface EpisodeMemoryDao {
    @Query("SELECT * FROM episodes WHERE status = 'active' ORDER BY event_at DESC, episode_id DESC LIMIT :limit")
    suspend fun listActive(limit: Int = MAX_EPISODES_SCAN): List<EpisodeMemory>

    @Query("SELECT * FROM episodes ORDER BY created_at DESC, episode_id DESC LIMIT :limit")
    suspend fun listAll(limit: Int = MAX_EPISODES_SCAN): List<EpisodeMemory>

    @Query("SELECT * FROM episodes WHERE episode_id = :episodeId")
    suspend fun get(episodeId: String): EpisodeMemory?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(episode: EpisodeMemory)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(episodes: List<EpisodeMemory>)

    @Query(
        "UPDATE episodes SET status = 'superseded', superseded_at = :supersededAt, superseded_by = :supersededBy, revision = revision + 1 " +
            "WHERE episode_id = :episodeId AND status = 'active'",
    )
    suspend fun markSuperseded(episodeId: String, supersededAt: Long, supersededBy: String?): Int

    @Query("DELETE FROM episodes WHERE episode_id = :episodeId")
    suspend fun delete(episodeId: String): Int
}
