package app.rianstudio.norvel.storage

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "companion_memory")
internal data class CompanionMemory(val origin: String, val registration: String, val revision: Long = 0,
    val summary: String = "", val recent: String = "[]", @PrimaryKey val slot: Int = 1)

@Dao
internal interface CompanionMemoryDao {
    @Query("SELECT * FROM companion_memory WHERE slot=1")
    suspend fun read(): CompanionMemory?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun write(state: CompanionMemory)
}
