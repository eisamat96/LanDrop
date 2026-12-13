package dev.emili.landrop.ui.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.toShape
import kotlinx.coroutines.delay
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.Transfer
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.ui.EmptyState
import dev.emili.landrop.ui.FollowNewest
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.HistoryList
import dev.emili.landrop.ui.matches
import kotlinx.coroutines.launch

/** The paired phone UI: history with a floating composer, a drawer for everything else, and the search screen. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PhoneScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    device: PhoneDevice,
    status: PhoneStatus?,
    transfers: Map<String, Transfer>,
    autoClean: Boolean,
    onAutoClean: (Boolean) -> Unit,
    onSync: () -> Unit,
    onUnpair: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf("") }
    var optionsId by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // The sync runs in a worker that takes a moment to start: show it as syncing from the touch on
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(status) { requested = false }
    LaunchedEffect(requested) { if (requested) { delay(3_000); requested = false } }
    val shown = when {
        requested && status?.tone != StatusTone.Busy -> PhoneStatus("Syncing with ${device.name}…", StatusTone.Busy)
        else -> status ?: PhoneStatus("Paired with ${device.name}", StatusTone.Ok)
    }
    val requestSync = { requested = true; onSync() }
    val pill = rememberStatusPillState(shown)
    val closeDrawerAnd = { action: () -> Unit -> scope.launch { drawer.close() }; action() }
    val showOptions = { item: ItemEntity -> focus.clearFocus(); optionsId = item.id }
    val closeSearch = { focus.clearFocus(); searching = false; query = "" }

    FollowNewest(items, listState)
    // The keyboard would stay up over the drawer
    LaunchedEffect(drawer.targetValue) { if (drawer.targetValue == DrawerValue.Open) focus.clearFocus() }
    BackHandler(enabled = searching) { closeSearch() }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !searching,
        drawerContent = {
            ModalDrawerSheet(drawerState = drawer) {
                DrawerContent(
                    device, autoClean, canClear = items.isNotEmpty(),
                    onSearch = { closeDrawerAnd { searching = true } },
                    onSync = { closeDrawerAnd(requestSync) },
                    onAutoClean = onAutoClean,
                    onUnpair = { closeDrawerAnd(onUnpair) },
                    onClear = { closeDrawerAnd { confirmClear = true } },
                )
            }
        },
    ) {
        val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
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
                SearchScreen(items, actions, transfers, query, { query = it }, closeSearch, showOptions)
            } else {
                MainScreen(
                    items, actions, device.name, shown, pill, transfers, listState, draft,
                    onDraftChange = { draft = it },
                    onSend = { if (draft.isNotBlank()) { actions.send(draft); draft = "" } },
                    onAdd = { adding = true },
                    onMenu = { scope.launch { drawer.open() } },
                    onSync = requestSync,
                    onOptions = showOptions,
                )
            }
        }
    }

    if (adding) AddSheet(device.name, actions) { adding = false }
    items.firstOrNull { it.id == optionsId }?.let { item ->
        ItemSheet(item, actions, transfers[item.id]) { optionsId = null }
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
private fun MainScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    targetName: String,
    status: PhoneStatus,
    pill: StatusPillState,
    transfers: Map<String, Transfer>,
    listState: LazyListState,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onAdd: () -> Unit,
    onMenu: () -> Unit,
    onSync: () -> Unit,
    onOptions: (ItemEntity) -> Unit,
) {
    val pull = rememberPullToRefreshState()
    val busy = status.tone == StatusTone.Busy
    // True from letting go until the pull has sprung back, so the label doesn't flip on its way out
    var released by remember { mutableStateOf(false) }
    LaunchedEffect(pull) {
        snapshotFlow { pull.distanceFraction == 0f }.collect { atRest -> if (atRest) released = false }
    }
    EdgeToEdgeScreen(
        title = "LanDrop",
        navigationIcon = MenuTwoLines,
        navigationLabel = "Open menu",
        onNavigation = onMenu,
        bottomBar = { ComposerField(draft, onDraftChange, "Send to $targetName", onAdd, onSend) },
        topExtra = if (status.pinned) 84.dp else 36.dp, // a pinned pill is several lines tall and stays
        // isRefreshing stays false: the pull always springs back and the pill shows the sync itself
        modifier = Modifier.pullToRefresh(
            isRefreshing = false, state = pull, enabled = !busy, threshold = 72.dp,
            onRefresh = { released = true; onSync() },
        ),
        overlay = {
            StatusPill(
                status, pill, pull, released, onSync,
                Modifier.align(Alignment.TopCenter).padding(top = 2.dp, start = 12.dp, end = 12.dp),
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            // A list only so that it can be pulled
            LazyColumn(Modifier.fillMaxSize().followPull(pull)) {
                item {
                    Box(Modifier.fillParentMaxSize()) {
                        EmptyState(
                            MaterialShapes.SoftBurst.toShape(), Icons.Default.SyncAlt, "Nothing here yet",
                            "Send text or files to $targetName, or receive them from it.", padding,
                        )
                    }
                }
            }
        } else {
            HistoryList(items, actions, transfers, listState, padding, Modifier.followPull(pull), onOptions)
        }
    }
}

@Composable
internal fun SearchScreen(
    items: List<ItemEntity>,
    actions: HistoryActions,
    transfers: Map<String, Transfer>,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    /** Null: items keep their ⋮ menu (desktop). */
    onOptions: ((ItemEntity) -> Unit)?,
    maxContentWidth: Dp = Dp.Unspecified,
) {
    val trimmed = query.trim()
    val results = remember(items, trimmed) { if (trimmed.isEmpty()) emptyList() else items.filter { it.matches(trimmed) } }
    val listState = rememberLazyListState()
    LaunchedEffect(trimmed) { listState.scrollToItem(0) }
    EdgeToEdgeScreen(
        title = "Search",
        navigationIcon = Icons.AutoMirrored.Filled.ArrowBack,
        navigationLabel = "Back",
        onNavigation = onBack,
        bottomBar = { SearchField(query, onQueryChange) },
        maxContentWidth = maxContentWidth,
    ) { padding ->
        when {
            trimmed.isEmpty() -> EmptyState(
                MaterialShapes.Cookie6Sided.toShape(), Icons.Default.Search, "Search history", "Text, links, file names or devices.", padding,
            )
            results.isEmpty() -> EmptyState(
                MaterialShapes.Cookie6Sided.toShape(), Icons.Default.Search, "No matches", "Nothing matches “$trimmed”.", padding,
            )
            else -> HistoryList(results, actions, transfers, listState, padding, onOptions = onOptions)
        }
    }
}

/** Two-line burger: lighter than the standard three-line icon. */
private val MenuTwoLines: ImageVector by lazy {
    ImageVector.Builder("MenuTwoLines", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
            moveTo(4f, 9f); lineTo(20f, 9f)
            moveTo(4f, 15f); lineTo(14f, 15f)
        }
    }.build()
}
