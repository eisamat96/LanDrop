package dev.emili.landrop.ui.desktop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.Transfer
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.ui.EmptyState
import dev.emili.landrop.ui.FollowNewest
import dev.emili.landrop.ui.GroupedMenu
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.HistoryList
import dev.emili.landrop.ui.MenuEntry
import dev.emili.landrop.ui.phone.AddSheet
import dev.emili.landrop.ui.phone.ComposerField
import dev.emili.landrop.ui.phone.EdgeToEdgeScreen
import dev.emili.landrop.ui.phone.PhoneStatus
import dev.emili.landrop.ui.phone.SearchScreen
import dev.emili.landrop.ui.phone.StatusPill
import dev.emili.landrop.ui.phone.StatusTone
import dev.emili.landrop.ui.phone.rememberStatusPillState

/** The list and the composer stop growing past this on a wide window. */
private val MaxContentWidth = 720.dp

/**
 * The desktop window, in the phone's design: floating composer with a + sheet, status pill, search screen.
 * No drawer or pull to sync (the desktop is the server, there is nothing to pull); items keep their ⋮ menu for the mouse.
 * Ctrl+F searches, Escape leaves search, Enter sends.
 */
@Composable
fun DesktopScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    targetName: String,
    /** Null: "Paired with [targetName]". */
    status: PhoneStatus?,
    transfers: Map<String, Transfer>,
    onPair: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val composerFocus = remember { FocusRequester() }
    val shown = status ?: PhoneStatus("Paired with $targetName", StatusTone.Ok)
    val closeSearch = { searching = false; query = "" }
    FollowNewest(items, listState)
    // Back in the main screen, typing goes straight to the composer
    LaunchedEffect(searching) { if (!searching) runCatching { composerFocus.requestFocus() } }

    val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Box(
        modifier.onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            if (e.key == Key.Escape && searching) {
                closeSearch()
                true
            } else if (e.key == Key.F && e.isCtrlPressed && items.isNotEmpty()) {
                searching = true
                true
            } else {
                false
            }
        },
    ) {
        AnimatedContent(
            targetState = searching,
            transitionSpec = {
                if (targetState) {
                    (fadeIn(fade) + slideInVertically(slide) { it / 12 }) togetherWith fadeOut(fade)
                } else {
                    fadeIn(fade) togetherWith (fadeOut(fade) + slideOutVertically(slide) { it / 12 })
                }
            },
            label = "screen",
        ) { search ->
            if (search) {
                SearchScreen(items, actions, transfers, query, { query = it }, closeSearch, onOptions = null, maxContentWidth = MaxContentWidth)
            } else {
                MainScreen(
                    items, actions, targetName, shown, transfers, listState, draft, composerFocus,
                    onDraftChange = { draft = it },
                    onSend = { if (draft.isNotBlank()) { actions.send(draft); draft = "" } },
                    onAdd = { adding = true },
                    onSearch = { searching = true },
                    onPair = onPair,
                    onSettings = onSettings,
                    onClear = { confirmClear = true },
                )
            }
        }
    }

    if (adding) AddSheet(targetName, actions) { adding = false }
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
private fun MainScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    targetName: String,
    status: PhoneStatus,
    transfers: Map<String, Transfer>,
    listState: LazyListState,
    draft: String,
    composerFocus: FocusRequester,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onAdd: () -> Unit,
    onSearch: () -> Unit,
    onPair: () -> Unit,
    onSettings: () -> Unit,
    onClear: () -> Unit,
) {
    val pill = rememberStatusPillState(status)
    // Never attached to the screen: the pill only reads it, and it stays at rest
    val pull = rememberPullToRefreshState()
    EdgeToEdgeScreen(
        title = "LanDrop",
        navigationIcon = null,
        navigationLabel = "",
        onNavigation = {},
        bottomBar = {
            ComposerField(
                draft, onDraftChange, "Send to $targetName", onAdd, onSend,
                enterSends = actions.enterSends, fieldModifier = Modifier.focusRequester(composerFocus),
            )
        },
        topExtra = if (status.pinned) 84.dp else 36.dp,
        maxContentWidth = MaxContentWidth,
        overlay = {
            // A click brings the text back; there is nothing to sync from this side
            StatusPill(
                status, pill, pull, released = false, onClick = {},
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 2.dp, start = 12.dp, end = 12.dp),
            )
        },
        actions = {
            if (items.isNotEmpty()) {
                IconButton(onClick = onSearch, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Search, "Search history (Ctrl+F)") }
            }
            IconButton(onClick = onPair, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.QrCode2, "Pair a phone") }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.MoreVert, "More") }
                GroupedMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    groups = listOf(
                        listOf(MenuEntry("Devices and settings", Icons.Default.Settings, run = onSettings)),
                        if (items.isEmpty()) emptyList()
                        else listOf(MenuEntry("Clear history", Icons.Default.DeleteSweep, destructive = true, run = onClear)),
                    ),
                )
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            EmptyState(
                MaterialShapes.SoftBurst.toShape(), Icons.Default.SyncAlt, "Nothing here yet",
                "Type below, drop files here, or press + to send to $targetName.", padding,
            )
        } else {
            HistoryList(items, actions, transfers, listState, padding)
        }
    }
}
