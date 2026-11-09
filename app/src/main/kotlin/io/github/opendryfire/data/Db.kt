// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.opendryfire.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

enum class SessionStatus { ACTIVE, COMPLETED, INTERRUPTED }

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    val targetId: String,
    val drillId: String,
    val distanceM: Double,
    val printScale: Double,
    val caliberMm: Double,
    /** SetupSnapshot JSON (CODE_STRUCTURE §3.1), so a session can be re-scored or resumed. */
    val setupJson: String,
    val status: SessionStatus = SessionStatus.ACTIVE,
    val notes: String = "",
)

@Entity(tableName = "strings", indices = [Index("sessionId")])
data class StringRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val index: Int,
    val startNs: Long?,
    val totalNs: Long?,
    val points: Double,
    val hits: Int,
    val misses: Int,
    val hitFactor: Double?,
    val passed: Boolean?,
    val resultJson: String,
)

/** Edits are stored on the shot (deleted / original position), never hard-deleted (S5). */
@Entity(tableName = "shots", indices = [Index("sessionId")])
data class ShotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val stringIndex: Int?,
    val index: Int,
    val tNs: Long,
    val uncertaintyNs: Long,
    val pxX: Double,
    val pxY: Double,
    val realX: Double,
    val realY: Double,
    val points: Double,
    val label: String,
    val zoneId: String?,
    val isMiss: Boolean,
    val flags: Int,
    val confidence: Double,
    val manual: Boolean = false,
    val heard: Boolean = false,
    val deleted: Boolean = false,
    val originalRealX: Double? = null,
    val originalRealY: Double? = null,
)

@Entity(tableName = "setups")
data class SetupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val lastUsedAt: Long,
    val json: String,
)

data class SessionRow(
    val id: Long, val startedAt: Long, val targetId: String, val drillId: String, val status: SessionStatus,
    val shots: Int, val points: Double,
)

@Dao
interface SessionDao {
    @Insert suspend fun insert(s: SessionEntity): Long
    @Update suspend fun update(s: SessionEntity)
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun get(id: Long): SessionEntity?
    @Query("SELECT * FROM sessions WHERE id = :id") fun observe(id: Long): Flow<SessionEntity?>
    @Query(
        """SELECT s.id, s.startedAt, s.targetId, s.drillId, s.status,
           (SELECT COUNT(*) FROM shots h WHERE h.sessionId = s.id AND h.deleted = 0) AS shots,
           (SELECT COALESCE(SUM(h.points), 0) FROM shots h WHERE h.sessionId = s.id AND h.deleted = 0) AS points
           FROM sessions s ORDER BY s.startedAt DESC""",
    )
    fun observeAll(): Flow<List<SessionRow>>
    @Query("SELECT * FROM sessions WHERE status = 'ACTIVE' OR status = 'INTERRUPTED' ORDER BY startedAt DESC LIMIT 1")
    suspend fun unfinished(): SessionEntity?
    @Query("UPDATE sessions SET status = :status, endedAt = :endedAt WHERE id = :id")
    suspend fun setStatus(id: Long, status: SessionStatus, endedAt: Long?)
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM sessions") suspend fun deleteAll()
}

@Dao
interface ShotDao {
    @Insert suspend fun insert(s: ShotEntity): Long
    @Update suspend fun update(s: ShotEntity)
    @Query("SELECT * FROM shots WHERE id = :id") suspend fun get(id: Long): ShotEntity?
    @Query("SELECT * FROM shots WHERE sessionId = :sessionId ORDER BY tNs") fun observeForSession(sessionId: Long): Flow<List<ShotEntity>>
    @Query("SELECT * FROM shots WHERE sessionId = :sessionId ORDER BY tNs") suspend fun forSession(sessionId: Long): List<ShotEntity>
    @Query("DELETE FROM shots WHERE sessionId = :sessionId") suspend fun deleteForSession(sessionId: Long)
    @Query("DELETE FROM shots") suspend fun deleteAll()
}

@Dao
interface StringDao {
    @Insert suspend fun insert(s: StringRunEntity): Long
    @Query("SELECT * FROM strings WHERE sessionId = :sessionId ORDER BY `index`") fun observeForSession(sessionId: Long): Flow<List<StringRunEntity>>
    @Query("SELECT * FROM strings WHERE sessionId = :sessionId ORDER BY `index`") suspend fun forSession(sessionId: Long): List<StringRunEntity>
    @Query("DELETE FROM strings WHERE sessionId = :sessionId") suspend fun deleteForSession(sessionId: Long)
    @Query("DELETE FROM strings") suspend fun deleteAll()
}

@Dao
interface SetupDao {
    @Insert suspend fun insert(s: SetupEntity): Long
    @Update suspend fun update(s: SetupEntity)
    @Query("SELECT * FROM setups WHERE id = :id") suspend fun get(id: Long): SetupEntity?
    @Query("DELETE FROM setups") suspend fun deleteAll()
}

@Database(
    entities = [SessionEntity::class, StringRunEntity::class, ShotEntity::class, SetupEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class OdfDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun shots(): ShotDao
    abstract fun strings(): StringDao
    abstract fun setups(): SetupDao

    companion object {
        fun create(context: Context): OdfDatabase =
            Room.databaseBuilder(context, OdfDatabase::class.java, "odf.db").build()
    }
}

class SessionRepository(private val db: OdfDatabase) {
    val sessions get() = db.sessions()
    val shots get() = db.shots()
    val strings get() = db.strings()
    val setups get() = db.setups()

    suspend fun deleteSession(id: Long) {
        db.shots().deleteForSession(id); db.strings().deleteForSession(id); db.sessions().delete(id)
    }

    suspend fun deleteAll() {
        db.shots().deleteAll(); db.strings().deleteAll(); db.sessions().deleteAll(); db.setups().deleteAll()
    }
}

