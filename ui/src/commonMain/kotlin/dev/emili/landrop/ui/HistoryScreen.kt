package dev.emili.landrop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SouthWest
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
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
    /** Picks a folder to send zipped; non-null turns the attach button into a Files / Folder menu. */
    val attachFolder: (() -> Unit)? get() = null
    /** Text: copy. Link: open in browser. File: open with the default app. */
    fun open(item: ItemEntity)
    fun copy(item: ItemEntity)
    fun delete(item: ItemEntity)
    fun clearAll()
}

/** Rows of the list: a day header or an item with its position inside that day's group. */
private sealed interface Row_ {
    val key: String
    data class Header(val label: String) : Row_ { override val key get() = "h:$label" }
    data class Entry(val item: ItemEntity, val first: Boolean, val last: Boolean) : Row_ { override val key get() = item.id }
}

private fun grouped(items: List<ItemEntity>): List<Row_> = buildList {
    items.groupBy { dayLabel(it.createdAt) }.forEach { (day, group) ->
        add(Row_.Header(day))
        group.forEachIndexed { i, item -> add(Row_.Entry(item, i == 0, i == group.lastIndex)) }
    }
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
    val rows = remember(shown) { grouped(shown) }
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
                else -> LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is Row_.Header -> Text(
                                row.label,
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp).animateItem(),
                            )
                            is Row_.Entry -> ItemRow(
                                row.item, actions, transfers[row.item.id], segmentShape(row.first, row.last),
                                Modifier.animateItem(),
                            )
                        }
                    }
                }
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

/** Expressive segmented list: big outer corners per day group, small ones between items. */
private fun segmentShape(first: Boolean, last: Boolean): Shape {
    val big = 24.dp
    val small = 6.dp
    return RoundedCornerShape(
        topStart = if (first) big else small, topEnd = if (first) big else small,
        bottomStart = if (last) big else small, bottomEnd = if (last) big else small,
    )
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
private fun EmptyState(shape: Shape, icon: ImageVector, title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(128.dp).clip(shape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            body, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 360.dp),
        )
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
private fun ItemRow(item: ItemEntity, actions: HistoryActions, transfer: Transfer?, shape: Shape, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = shape,
        modifier = modifier.fillMaxWidth().clip(shape).clickable { actions.open(item) },
    ) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val thumb = remember(item.id, item.localPath) { if (item.mime?.startsWith("image/") == true) actions.thumbnail(item) else null }
            if (thumb != null) {
                AsyncImage(
                    model = thumb, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)),
                )
            } else {
                KindBadge(item)
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                when (item.kind) {
                    Kind.FILE -> {
                        Text(
                            item.fileName ?: "file", style = MaterialTheme.typography.titleSmallEmphasized,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        item.size?.let {
                            Text(formatSize(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Kind.LINK -> Text(
                        item.text.orEmpty(), color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Medium,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    Kind.TEXT -> Text(item.text.orEmpty(), style = MaterialTheme.typography.bodyLarge, maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
                if (transfer != null) {
                    LinearWavyProgressIndicator(progress = { transfer.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                }
                Spacer(Modifier.height(4.dp))
                Meta(item, transfer)
                item.error?.takeIf { !item.delivered }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (item.kind != Kind.FILE) {
                FilledTonalIconButton(onClick = { actions.copy(item) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.ContentCopy, "Copy", Modifier.size(20.dp))
                }
            }
            Box {
                IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.MoreVert, "More") }
                GroupedMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    groups = listOf(
                        buildList {
                            if (item.kind != Kind.TEXT && (item.kind == Kind.LINK || item.localPath != null)) {
                                add(MenuEntry("Open", Icons.AutoMirrored.Filled.OpenInNew) { actions.open(item) })
                            }
                            if (item.kind != Kind.FILE) add(MenuEntry("Copy", Icons.Default.ContentCopy) { actions.copy(item) })
                            actions.extraActions(item).forEach { add(MenuEntry(it.label, it.icon, run = it.run)) }
                        },
                        listOf(MenuEntry("Delete", Icons.Default.Delete, destructive = true) { actions.delete(item) }),
                    ),
                )
            }
        }
    }
}

/** Kind icon in an expressive shape: text = cookie, link = clover, file = rounded square. */
@Composable
private fun KindBadge(item: ItemEntity) {
    val (shape, container, content) = when (item.kind) {
        Kind.TEXT -> Triple(MaterialShapes.Cookie9Sided.toShape(), MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        Kind.LINK -> Triple(MaterialShapes.Clover4Leaf.toShape(), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        Kind.FILE -> Triple(MaterialShapes.Square.toShape(), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
    }
    Box(Modifier.size(56.dp).clip(shape).background(container), contentAlignment = Alignment.Center) {
        Icon(item.icon(), null, Modifier.size(24.dp), tint = content)
    }
}

/** "↙ fedora · 14:05" (received) or "↗ fedora · 14:05 · delivered" (sent). */
@Composable
private fun Meta(item: ItemEntity, transfer: Transfer?) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        val incoming = item.direction == Direction.IN
        Icon(
            if (incoming) Icons.Default.SouthWest else Icons.Default.NorthEast, if (incoming) "Received" else "Sent",
            Modifier.size(14.dp), tint = if (incoming) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.size(4.dp))
        val status = when {
            transfer != null -> "Sending… ${(transfer.fraction * 100).toInt()}%"
            incoming -> "${item.peer} · ${formatClock(item.createdAt)}"
            else -> "${item.peer} · ${formatClock(item.createdAt)}"
        }
        Text(status, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!incoming && transfer == null) {
            Spacer(Modifier.size(8.dp))
            val delivered = item.delivered
            Text(
                if (delivered) "Delivered" else "Waiting",
                style = MaterialTheme.typography.labelSmall,
                color = if (delivered) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (delivered) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

private fun ItemEntity.icon(): ImageVector = when (kind) {
    Kind.TEXT -> Icons.AutoMirrored.Filled.Notes
    Kind.LINK -> Icons.Default.Link
    Kind.FILE -> if (mime?.startsWith("image/") == true) Icons.Default.Image else Icons.AutoMirrored.Filled.InsertDriveFile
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
