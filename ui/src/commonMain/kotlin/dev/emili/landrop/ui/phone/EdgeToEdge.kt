package dev.emili.landrop.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal val TopBarHeight = 56.dp

/** How far the top and bottom scrims fade out past their bar, over the content. */
private val TopFade = 28.dp
private val BottomFade = 40.dp

/**
 * A screen whose content runs under the system bars, with its top and bottom bars floating over it
 * on fading scrims. [content] gets the padding that keeps its first and last elements clear of them.
 */
@Composable
internal fun EdgeToEdgeScreen(
    title: String,
    /** Null: no navigation button (the desktop window). */
    navigationIcon: ImageVector?,
    navigationLabel: String,
    onNavigation: () -> Unit,
    /** Floating content (field, buttons) at the bottom; stays above the keyboard. */
    bottomBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    /** Extra room under the top bar for [overlay]. */
    topExtra: Dp = 0.dp,
    /** Drawn below the top bar, over the content. */
    overlay: @Composable BoxScope.() -> Unit = {},
    /** Buttons at the end of the top bar. */
    actions: @Composable RowScope.() -> Unit = {},
    /** On a wide window the list and the bottom bar stay this wide, centred; the scrims still span the window. */
    maxContentWidth: Dp = Dp.Unspecified,
    content: @Composable (PaddingValues) -> Unit,
) {
    // Measured, not BoxWithConstraints: a subcomposition would make focus requests in LaunchedEffects run before the fields exist
    var width by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val extraSide = if (maxContentWidth == Dp.Unspecified || width == 0) {
        0.dp
    } else {
        ((with(density) { width.toDp() } - maxContentWidth) / 2).coerceAtLeast(0.dp)
    }
    val surface = MaterialTheme.colorScheme.surfaceContainerLowest
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val sidePadding = sides.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val start = sidePadding.calculateStartPadding(direction) + 12.dp + extraSide
    val end = sidePadding.calculateEndPadding(direction) + 12.dp + extraSide
    val bars = remember { BarSizes() }
    val padding = remember(density, statusBar, topExtra, start, end) {
        OverlayPadding(bars, density, statusBar + TopBarHeight + topExtra, start, end)
    }
    Box(modifier.fillMaxSize().onSizeChanged { width = it.width }.drawBehind { drawRect(surface) }) {
        // No Scaffold or Surface here to set it: text would be black in dark theme
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content(padding) }

        // Bottom: content fades out behind the floating field, down to the screen edge
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .drawBehind {
                    drawRect(
                        Brush.verticalGradient(
                            0f to surface.copy(alpha = 0f),
                            0.35f to surface.copy(alpha = 0.6f),
                            0.7f to surface.copy(alpha = 0.9f),
                            1f to surface.copy(alpha = 0.97f),
                        ),
                    )
                },
        ) {
            Box(Modifier.fillMaxWidth().height(BottomFade))
            Box(
                Modifier.fillMaxWidth().onSizeChanged { bars.bottom = it.height }.blockTouches()
                    .windowInsetsPadding(sides)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom))
                    .padding(start = 12.dp + extraSide, end = 12.dp + extraSide, top = 4.dp, bottom = 8.dp),
            ) { bottomBar() }
        }

        // Top: solid under the status bar, fading past the title
        Box(
            Modifier.fillMaxWidth().height(statusBar + TopBarHeight + TopFade).drawBehind {
                val bar = (statusBar + TopBarHeight).toPx() / size.height
                drawRect(
                    Brush.verticalGradient(
                        0f to surface,
                        bar * 0.7f to surface.copy(alpha = 0.95f),
                        bar to surface.copy(alpha = 0.75f),
                        1f to surface.copy(alpha = 0f),
                    ),
                )
            },
        )
        CenterAlignedTopAppBar(
            title = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
            navigationIcon = {
                if (navigationIcon != null) {
                    IconButton(onClick = onNavigation, shapes = IconButtonDefaults.shapes()) { Icon(navigationIcon, navigationLabel) }
                }
            },
            actions = actions,
            expandedHeight = TopBarHeight,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = surface.copy(alpha = 0f), scrolledContainerColor = surface.copy(alpha = 0f),
            ),
            modifier = Modifier.blockTouches(),
        )
        Box(Modifier.fillMaxWidth().statusBarsPadding().windowInsetsPadding(sides).padding(top = TopBarHeight, start = extraSide, end = extraSide)) { overlay() }
    }
}

/** Bar measurements, read by [OverlayPadding] at layout time so the keyboard animation doesn't recompose the list. */
@Stable
private class BarSizes {
    var bottom by mutableIntStateOf(0)
}

@Stable
private class OverlayPadding(
    private val bars: BarSizes,
    private val density: Density,
    private val top: Dp,
    private val start: Dp,
    private val end: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) start else end
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) end else start
    override fun calculateTopPadding() = top
    override fun calculateBottomPadding() = with(density) { bars.bottom.toDp() } + 16.dp
}

/** The bars have no opaque background: without this, a tap on them would open the item underneath. */
private fun Modifier.blockTouches() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent() }
}
