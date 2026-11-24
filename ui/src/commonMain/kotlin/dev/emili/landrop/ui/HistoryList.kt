package dev.emili.landrop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.SouthWest
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.key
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

/** Newest is on top: follow it when something arrives or is sent, unless the user scrolled far down to read. */
@Composable
internal fun FollowNewest(items: List<ItemEntity>, listState: LazyListState) {
    val newest = items.firstOrNull()
    LaunchedEffect(newest?.id) {
        if (newest != null && (listState.firstVisibleItemIndex <= 3 || newest.direction == Direction.OUT)) {
            listState.animateScrollToItem(0)
        }
    }
}

/** Day-grouped segmented list of history items, shared by the desktop window and the phone screens. */
@Composable
internal fun HistoryList(
    items: List<ItemEntity>,
    actions: HistoryActions,
    transfers: Map<String, Transfer>,
    listState: LazyListState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** Long press opens the item's options elsewhere (the phone's sheet); null shows a ⋮ button with a dropdown. */
    onOptions: ((ItemEntity) -> Unit)? = null,
) {
    val rows = remember(items) { grouped(items) }
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier.fillMaxSize(),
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
                    Modifier.animateItem(), onOptions,
                )
            }
        }
    }
}

/** Expressive segmented list: big outer corners per day group, small ones between items. */
internal fun segmentShape(first: Boolean, last: Boolean): Shape {
    val big = 24.dp
    val small = 6.dp
    return RoundedCornerShape(
        topStart = if (first) big else small, topEnd = if (first) big else small,
        bottomStart = if (last) big else small, bottomEnd = if (last) big else small,
    )
}

@Composable
private fun ItemRow(item: ItemEntity, actions: HistoryActions, transfer: Transfer?, shape: Shape, modifier: Modifier, onOptions: ((ItemEntity) -> Unit)?) {
    val click = if (onOptions == null) {
        Modifier.clickable { actions.open(item) }
    } else {
        Modifier.combinedClickable(onLongClickLabel = "Options", onLongClick = { onOptions(item) }) { actions.open(item) }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = shape,
        modifier = modifier.fillMaxWidth().clip(shape).then(click),
    ) {
        Row(
            Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = if (onOptions == null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ItemSummary(item, actions, transfer, Modifier.weight(1f))
            if (item.kind != Kind.FILE) {
                if (onOptions != null) Spacer(Modifier.size(8.dp))
                FilledTonalIconButton(onClick = { actions.copy(item) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.ContentCopy, "Copy", Modifier.size(20.dp))
                }
            }
            if (onOptions == null) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.MoreVert, "Options") }
                    GroupedMenu(expanded = menu, onDismiss = { menu = false }, groups = itemOptions(item, actions))
                }
            }
        }
    }
}

/** What can be done with [item], as groups; the destructive ones come last. */
internal fun itemOptions(item: ItemEntity, actions: HistoryActions): List<List<MenuEntry>> = listOf(
    buildList {
        if (item.kind != Kind.TEXT && (item.kind == Kind.LINK || item.localPath != null)) {
            add(MenuEntry("Open", Icons.AutoMirrored.Filled.OpenInNew) { actions.open(item) })
        }
        if (item.kind != Kind.FILE) add(MenuEntry("Copy", Icons.Default.ContentCopy) { actions.copy(item) })
        actions.extraActions(item).forEach { add(MenuEntry(it.label, it.icon, run = it.run)) }
    },
    listOf(MenuEntry("Delete", Icons.Default.Delete, destructive = true) { actions.delete(item) }),
)

/** The item itself: thumbnail or kind badge, its text or file name, and where it came from. */
@Composable
internal fun ItemSummary(item: ItemEntity, actions: HistoryActions, transfer: Transfer?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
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

internal fun ItemEntity.matches(q: String): Boolean =
    text?.contains(q, ignoreCase = true) == true ||
        fileName?.contains(q, ignoreCase = true) == true ||
        peer.contains(q, ignoreCase = true)

@Composable
internal fun EmptyState(shape: Shape, icon: ImageVector, title: String, body: String, contentPadding: PaddingValues = PaddingValues(0.dp)) {
    Column(
        Modifier.fillMaxSize().padding(contentPadding).padding(32.dp),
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
