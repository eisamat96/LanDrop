package dev.emili.landrop.ui

import androidx.compose.ui.graphics.vector.ImageVector
import dev.emili.landrop.core.db.ItemEntity

/** A platform-specific entry in an item's menu ("Show in folder", "Share…"). */
class ItemAction(val label: String, val icon: ImageVector, val run: () -> Unit)

/** What the user can do with history items; each platform implements copy/open its own way. */
interface HistoryActions {
    /** Desktop: Enter sends, Shift+Enter is a newline. Phone keyboards keep Enter as newline. */
    val enterSends: Boolean get() = false
    /** Extra menu entries for [item]. */
    fun extraActions(item: ItemEntity): List<ItemAction> = emptyList()
    /** Something Coil can load (File, Uri) to show as a thumbnail, or null for the kind icon. */
    fun thumbnail(item: ItemEntity): Any? = null
    fun send(text: String)
    fun sendClipboard()
    /** Null hides the Files tile (desktop also accepts drag and drop). */
    val attach: (() -> Unit)?
    /** Picks a folder to send zipped; null hides the Folder tile. */
    val attachFolder: (() -> Unit)? get() = null
    /** Text: copy. Link: open in browser. File: open with the default app. */
    fun open(item: ItemEntity)
    fun copy(item: ItemEntity)
    fun delete(item: ItemEntity)
    fun clearAll()
}
