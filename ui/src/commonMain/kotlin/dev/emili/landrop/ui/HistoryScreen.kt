package dev.emili.landrop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.Transfer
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
    /** Null hides the attach button (desktop also accepts drag and drop). */
    val attach: (() -> Unit)?
    /** Picks a folder to send zipped; non-null turns the attach button into a Files / Folder menu. */
    val attachFolder: (() -> Unit)? get() = null
    /** Text: copy. Link: open in browser. File: open with the default app. */
    fun open(item: ItemEntity)
    fun copy(item: ItemEntity)
    fun delete(item: ItemEntity)
    fun clearAll()
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun HistoryScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    targetName: String,
    modifier: Modifier = Modifier,
    banner: String? = null,
    /** Shows a loading indicator next to the banner (syncing, receiving). */
    busy: Boolean = false,
    transfers: Map<String, Transfer> = emptyMap(),
    topActions: @Composable RowScope.() -> Unit = {},
    /** Platform entries for the top bar's overflow menu; "Clear history" gets its own group after them. */
    menuItems: List<MenuEntry> = emptyList(),
) {
    var confirmClear by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val closeSearch = { searching = false; query = "" }
    BackHandler(enabled = searching) { closeSearch() }
    val shown = remember(items, query) { if (query.isBlank()) items else items.filter { it.matches(query.trim()) } }
    val listState = rememberLazyListState()
    FollowNewest(items, listState)
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        SearchField(query, { query = it }, closeSearch)
                    } else {
                        Column {
                            Text("LanDrop", style = MaterialTheme.typography.titleLargeEmphasized)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.SyncAlt, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.size(4.dp))
                                Text(
                                    targetName, style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = closeSearch, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, "Close search") }
                    } else {
                        if (items.isNotEmpty()) {
                            IconButton(onClick = { searching = true }, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.Search, "Search history")
                            }
                        }
                        topActions()
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.MoreVert, "More") }
                            GroupedMenu(
                                expanded = menu,
                                onDismiss = { menu = false },
                                groups = listOf(
                                    menuItems,
                                    if (items.isEmpty()) emptyList()
                                    else listOf(MenuEntry("Clear history", Icons.Default.DeleteSweep, destructive = true) { confirmClear = true }),
                                ),
                            )
                        }
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                ),
            )
        },
        bottomBar = { Composer(actions, targetName) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            AnimatedVisibility(banner != null) {
                StatusBanner(banner.orEmpty(), busy)
            }
            when {
                items.isEmpty() -> EmptyState(
                    MaterialShapes.SoftBurst.toShape(), Icons.Default.SyncAlt, "Nothing here yet",
                    "Send text or files to $targetName, or receive them from it.",
                )
                shown.isEmpty() -> EmptyState(MaterialShapes.Cookie6Sided.toShape(), Icons.Default.Search, "No matches", "Nothing matches “$query”.")
                else -> HistoryList(shown, actions, transfers, listState, PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp))
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            icon = { Icon(Icons.Default.DeleteSweep, null) },
            title = { Text("Clear history?") },
            text = { Text("Removes every entry from this device's history. Received files stay where they were saved.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; actions.clearAll() }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StatusBanner(text: String, busy: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                LoadingIndicator(Modifier.size(28.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.size(10.dp))
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun Composer(actions: HistoryActions, targetName: String) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = { if (text.isNotBlank()) { actions.send(text); text = "" } }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                val buttonRow = Modifier.padding(vertical = 4.dp)
                actions.attach?.let { attach ->
                    val folder = actions.attachFolder
                    var menu by remember { mutableStateOf(false) }
                    Box(buttonRow) {
                        IconButton(onClick = { if (folder == null) attach() else menu = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.AttachFile, "Send files")
                        }
                        if (folder != null) {
                            GroupedMenu(
                                expanded = menu,
                                onDismiss = { menu = false },
                                groups = listOf(
                                    listOf(
                                        MenuEntry("Files…", Icons.AutoMirrored.Filled.InsertDriveFile, run = attach),
                                        MenuEntry("Folder (as .zip)…", Icons.Default.Folder, run = folder),
                                    ),
                                ),
                            )
                        }
                    }
                }
                IconButton(onClick = actions::sendClipboard, shapes = IconButtonDefaults.shapes(), modifier = buttonRow) {
                    Icon(Icons.Default.ContentPaste, "Send clipboard")
                }
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Send to $targetName", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    maxLines = 5,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (actions.enterSends && e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                            send(); true
                        } else false
                    },
                )
            }
            Spacer(Modifier.size(8.dp))
            FilledIconButton(
                onClick = send,
                enabled = text.isNotBlank(),
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(56.dp),
            ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text("Search history") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth().padding(end = 4.dp).focusRequester(focus).onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { onClose(); true } else false
        },
    )
}
