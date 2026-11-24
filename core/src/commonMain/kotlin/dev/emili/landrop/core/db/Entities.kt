package dev.emili.landrop.core.db

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import dev.emili.landrop.core.ItemDto
import dev.emili.landrop.core.Kind

enum class Direction { IN, OUT }

/**
 * One history (pastebin) entry. [id] is a UUID chosen by the sender, so re-sending after a lost
 * response never duplicates. [peer] is the other device's name. [localPath]: desktop = file path;
 * Android = MediaStore URI for received files, cache path for files waiting to be sent.
 */
@Entity(tableName = "items", indices = [Index("created_at")])
data class ItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val direction: Direction,
    val kind: Kind,
    val peer: String,
    val text: String? = null,
    @ColumnInfo(name = "file_name") val fileName: String? = null,
    val mime: String? = null,
    val size: Long? = null,
    @ColumnInfo(name = "local_path") val localPath: String? = null,
    val delivered: Boolean = false,
    @ColumnInfo(name = "delivered_at") val deliveredAt: Long? = null,
    val error: String? = null,
) {
    fun toDto() = ItemDto(id, createdAt, kind, text, fileName, mime, size)
}

fun ItemDto.toIncoming(peer: String, localPath: String?, now: Long) = ItemEntity(
    id = id, createdAt = createdAt, direction = Direction.IN, kind = kind, peer = peer, text = text,
    fileName = fileName, mime = mime, size = size, localPath = localPath, delivered = true, deliveredAt = now,
)

/**
 * A paired device. On the phone: the desktop ([fingerprint] = its pinned cert, [token] = bearer token).
 * On the desktop: a phone ([token] = SHA-256 of its bearer token, never the token itself).
 */
@Entity(tableName = "peers", indices = [Index("token", unique = true)])
data class PeerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val fingerprint: String = "",
    val token: String,
    /** Comma-separated addresses from the pairing QR. */
    val hosts: String = "",
    val port: Int = 0,
    @ColumnInfo(name = "last_host") val lastHost: String? = null,
    @ColumnInfo(name = "last_seen") val lastSeen: Long? = null,
    @ColumnInfo(name = "paired_at") val pairedAt: Long,
    /**
     * FCM registration token for the wake ping. On the desktop: where to ping that phone. On the phone: the
     * token this desktop was last given. Re-pairing writes a new row, which clears it on both sides.
     */
    @ColumnInfo(name = "push_token") val pushToken: String? = null,
)
