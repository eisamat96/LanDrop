package dev.emili.landrop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.Transfer
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.formatSize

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
    /** Null hides the attach button (desktop also accepts drag and drop). */
    val attach: (() -> Unit)?
    /** Text: copy. Link: open in browser. File: open with the default app. */
    fun open(item: ItemEntity)
    fun copy(item: ItemEntity)
    fun delete(item: ItemEntity)
    fun clearAll()
}

@Composable
fun HistoryScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    targetName: String,
    modifier: Modifier = Modifier,
    banner: String? = null,
    transfers: Map<String, Transfer> = emptyMap(),
    topActions: @Composable RowScope.() -> Unit = {},
) {
    var confirmClear by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val shown = remember(items, query) { if (query.isBlank()) items else items.filter { it.matches(query.trim()) } }
    val listState = rememberLazyListState()
    // Newest is on top: follow it when something arrives or is sent, unless the user scrolled far down to read
    val newest = items.firstOrNull()
    LaunchedEffect(newest?.id) {
        if (newest != null && (listState.firstVisibleItemIndex <= 3 || newest.direction == Direction.OUT)) {
            listState.animateScrollToItem(0)
        }
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        SearchField(query, { query = it }) { searching = false; query = "" }
                    } else {
                        Text("LanDrop")
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Default.Close, "Close search") }
                    } else {
                        if (items.isNotEmpty()) {
                            IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search history") }
                        }
                        topActions()
                        if (items.isNotEmpty()) {
                            IconButton(onClick = { confirmClear = true }) { Icon(Icons.Default.DeleteSweep, "Clear history") }
                        }
                    }
                },
            )
        },
        bottomBar = { Composer(actions, targetName) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (banner != null) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(banner, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Nothing here yet. Send text or files to $targetName, or receive them from it.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("No items match “$query”.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(shown, key = { it.id }) { ItemRow(it, actions, transfers[it.id]) }
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("Removes every entry from this device's history. Received files stay where they were saved.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; actions.clearAll() }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Composer(actions: HistoryActions, targetName: String) {
    var text by rememberSaveable { mutableStateOf("") }
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            actions.attach?.let { attach -> IconButton(onClick = attach) { Icon(Icons.Default.AttachFile, "Send files") } }
            IconButton(onClick = actions::sendClipboard) { Icon(Icons.Default.ContentPaste, "Send clipboard") }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Send to $targetName") },
                maxLines = 5,
                modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                    if (actions.enterSends && e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                        if (text.isNotBlank()) { actions.send(text); text = "" }
                        true
                    } else false
                },
            )
            IconButton(
                onClick = { actions.send(text); text = "" },
                enabled = text.isNotBlank(),
            ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

@Composable
private fun ItemRow(item: ItemEntity, actions: HistoryActions, transfer: Transfer?) {
    var menu by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth().clickable { actions.open(item) }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            val thumb = remember(item.id, item.localPath) { if (item.mime?.startsWith("image/") == true) actions.thumbnail(item) else null }
            if (thumb != null) {
                AsyncImage(
                    model = thumb, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
                )
            } else {
                Icon(item.icon(), null, Modifier.padding(top = 2.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                when (item.kind) {
                    Kind.FILE -> {
                        Text(item.fileName ?: "file", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        item.size?.let { Text(formatSize(it), style = MaterialTheme.typography.bodySmall) }
                    }
                    Kind.LINK -> Text(
                        item.text.orEmpty(), color = MaterialTheme.colorScheme.primary,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    Kind.TEXT -> Text(item.text.orEmpty(), maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(4.dp))
                if (transfer != null) {
                    LinearProgressIndicator(progress = { transfer.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                }
                Text(
                    if (transfer != null) "Sending… ${(transfer.fraction * 100).toInt()}%" else item.meta(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.error?.takeIf { !item.delivered }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (item.kind != Kind.FILE) {
                IconButton(onClick = { actions.copy(item) }) { Icon(Icons.Default.ContentCopy, "Copy") }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (item.kind != Kind.TEXT && (item.kind == Kind.LINK || item.localPath != null)) {
                        DropdownMenuItem(
                            text = { Text("Open") },
                            leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                            onClick = { menu = false; actions.open(item) },
                        )
                    }
                    actions.extraActions(item).forEach { action ->
                        DropdownMenuItem(
                            text = { Text(action.label) },
                            leadingIcon = { Icon(action.icon, null) },
                            onClick = { menu = false; action.run() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                        onClick = { menu = false; actions.delete(item) },
                    )
                }
            }
        }
    }
}

private fun ItemEntity.icon(): ImageVector = when (kind) {
    Kind.TEXT -> Icons.Default.Notes
    Kind.LINK -> Icons.Default.Link
    Kind.FILE -> if (mime?.startsWith("image/") == true) Icons.Default.Image else Icons.Default.InsertDriveFile
}

private fun ItemEntity.meta(): String = buildString {
    if (direction == Direction.IN) append("From $peer · ${formatTime(createdAt)}")
    else {
        append("To $peer · ${formatTime(createdAt)} · ")
        append(if (delivered) "delivered" else "waiting")
    }
}

private fun ItemEntity.matches(q: String): Boolean =
    text?.contains(q, ignoreCase = true) == true ||
        fileName?.contains(q, ignoreCase = true) == true ||
        peer.contains(q, ignoreCase = true)

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text("Search history") },
        singleLine = true,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { onClose(); true } else false
        },
    )
}
