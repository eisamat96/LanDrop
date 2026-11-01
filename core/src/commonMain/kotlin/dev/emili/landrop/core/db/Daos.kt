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

    @Query("UPDATE items SET delivered = 1, delivered_at = :at, error = NULL WHERE direction = 'OUT' AND id IN (:ids)")
    suspend fun markDelivered(ids: List<String>, at: Long)

    @Query("UPDATE items SET error = :error WHERE id = :id")
    suspend fun setError(id: String, error: String?)

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM items")
    suspend fun deleteAll()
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

    @Delete
    suspend fun delete(peer: PeerEntity)
}
