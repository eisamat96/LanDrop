package dev.emili.landrop.core.db

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Query("SELECT * FROM items ORDER BY created_at DESC")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    /** Returns -1 when the id already exists (idempotent receive). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: ItemEntity): Long

    @Update
    suspend fun update(item: ItemEntity)

    @Query("SELECT * FROM items WHERE direction = 'OUT' AND delivered = 0 ORDER BY created_at")
    suspend fun pendingOut(): List<ItemEntity>

    /** Deliverable OUT items (no error such as a deleted file), for the `/wait` long-poll. */
    @Query("SELECT COUNT(*) FROM items WHERE direction = 'OUT' AND delivered = 0 AND error IS NULL")
    fun observeDeliverableOut(): Flow<Int>

    @Query("UPDATE items SET delivered = 1, delivered_at = :at, error = NULL WHERE direction = 'OUT' AND id IN (:ids)")
    suspend fun markDelivered(ids: List<String>, at: Long)

    @Query("UPDATE items SET error = :error WHERE id = :id")
    suspend fun setError(id: String, error: String?)

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM items")
    suspend fun deleteAll()

    /** Ids of finished items older than [before]; files still waiting to be sent are kept. */
    @Query("SELECT id FROM items WHERE created_at < :before AND (direction = 'IN' OR delivered = 1)")
    suspend fun finishedBefore(before: Long): List<String>

    @Query("DELETE FROM items WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<String>)
}

/** How long history is kept when auto-clean is on. */
const val AUTO_CLEAN_DAYS = 30

/**
 * Removes history entries older than [AUTO_CLEAN_DAYS] (only the entries: received files stay where
 * they were saved). Returns the removed ids so callers can drop per-item caches such as thumbnails.
 */
suspend fun ItemDao.autoClean(now: Long): List<String> {
    val ids = finishedBefore(now - AUTO_CLEAN_DAYS * 24L * 60 * 60 * 1000)
    ids.chunked(500).forEach { deleteIds(it) }
    return ids
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peers ORDER BY paired_at")
    fun observeAll(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers ORDER BY paired_at")
    suspend fun all(): List<PeerEntity>

    @Query("SELECT * FROM peers WHERE token = :token")
    suspend fun byToken(token: String): PeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: PeerEntity)

    @Query("UPDATE peers SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("UPDATE peers SET last_host = :host, last_seen = :at WHERE id = :id")
    suspend fun seen(id: String, host: String?, at: Long)

    @Query("UPDATE peers SET push_token = :token WHERE id = :id")
    suspend fun setPushToken(id: String, token: String?)

    @Query("UPDATE peers SET push_token = NULL")
    suspend fun clearPushTokens()

    @Delete
    suspend fun delete(peer: PeerEntity)
}
