package dev.emili.landrop.ui.phone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

enum class StatusTone { Ok, Busy, Offline, Problem }

/** Sync status shown by the pill. [pinned] = needs the user, so it never collapses. */
@Immutable
data class PhoneStatus(val text: String, val tone: StatusTone, val pinned: Boolean = false)

/** Whether the pill shows its text; lives above the screens so coming back from search doesn't reopen it. */
@Stable
internal class StatusPillState {
    var expanded by mutableStateOf(true)
        private set
    var opens by mutableIntStateOf(0)
        private set

    fun open() { opens++ }

    suspend fun runFor(status: PhoneStatus) {
        expanded = true
        if (status.pinned || status.tone == StatusTone.Busy) return
        delay(if (status.tone == StatusTone.Ok) 4_000 else 8_000)
        expanded = false
    }
}

@Composable
internal fun rememberStatusPillState(status: PhoneStatus?): StatusPillState {
    val state = remember { StatusPillState() }
    LaunchedEffect(status, state.opens) { if (status != null) state.runFor(status) }
    return state
}

/** Pull-to-sync progress: 0 = at rest, 1 = releasing syncs. Read it in layout or draw, it changes every frame. */
private fun PullToRefreshState.pull() = distanceFraction.coerceIn(0f, 1.6f)

/** The list follows the finger a little while pulling. */
internal fun Modifier.followPull(pull: PullToRefreshState) = graphicsLayer { translationY = pull.pull() * 44.dp.toPx() }

/**
 * Floating status: a pill with the text when something changes, shrinking to a circle once it's old news.
 * While the list is pulled down it follows, and stretches into "Pull to sync" / "Let go to sync".
 */
@Composable
internal fun StatusPill(
    status: PhoneStatus,
    state: StatusPillState,
    pull: PullToRefreshState,
    /** Just released past the threshold: the label must not flip back while the pull springs home. */
    released: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = status.tone == StatusTone.Busy
    val pulling by remember(pull) { derivedStateOf { pull.distanceFraction > 0.02f } }
    val pastThreshold by remember(pull) { derivedStateOf { pull.distanceFraction >= 1f } }
    val armed = pastThreshold && !busy
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(armed) { if (armed) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }

    val colors = MaterialTheme.colorScheme
    val (container, content) = when {
        armed -> colors.primary to colors.onPrimary
        pulling -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> when (status.tone) {
            StatusTone.Ok, StatusTone.Busy -> colors.secondaryContainer to colors.onSecondaryContainer
            StatusTone.Offline -> colors.surfaceContainerHighest to colors.onSurfaceVariant
            StatusTone.Problem -> colors.errorContainer to colors.onErrorContainer
        }
    }
    val colorSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val animatedContainer by animateColorAsState(container, colorSpec, label = "pillContainer")
    val animatedContent by animateColorAsState(content, colorSpec, label = "pillContent")
    val pop = animateFloatAsState(if (armed) 1.1f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "pillPop")
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Surface(
        onClick = { state.open(); onClick() },
        shape = RoundedCornerShape(20.dp),
        color = animatedContainer,
        contentColor = animatedContent,
        shadowElevation = 4.dp,
        modifier = modifier
            .graphicsLayer {
                translationY = pull.pull() * 24.dp.toPx()
                scaleX = pop.value
                scaleY = pop.value
            }
            .semantics {
                contentDescription = status.text
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val icon = if (pulling && !busy) null else status.tone
            Crossfade(icon, animationSpec = effects, label = "pillIcon") { tone ->
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when (tone) {
                        // Pulling: the shape morphs with the finger, then carries on by itself once syncing
                        null -> LoadingIndicator({ pull.pull().coerceAtMost(1f) }, Modifier.size(24.dp), color = animatedContent)
                        StatusTone.Busy -> LoadingIndicator(Modifier.size(24.dp), color = animatedContent)
                        StatusTone.Ok -> Icon(Icons.Default.Check, null, Modifier.size(20.dp))
                        StatusTone.Offline -> Icon(Icons.Default.CloudOff, null, Modifier.size(20.dp))
                        StatusTone.Problem -> Icon(Icons.Default.PriorityHigh, null, Modifier.size(20.dp))
                    }
                }
            }
            AnimatedContent(
                targetState = status.takeIf { state.expanded && (busy || !pulling) },
                // Progress ("42%") updates in place; only a different message animates
                contentKey = { if (it?.tone == StatusTone.Busy) StatusTone.Busy else it?.text },
                transitionSpec = {
                    fadeIn(effects) togetherWith fadeOut(effects) using SizeTransform(clip = true) { _, _ -> spatial }
                },
                contentAlignment = Alignment.CenterStart,
                label = "pillText",
            ) { shown ->
                // Same height as the icon when empty, so the text only grows sideways
                if (shown != null) PillText(shown.text) else Spacer(Modifier.height(24.dp))
            }
            PullLabel(pull, armed = armed || released)
        }
    }
}

/** "Pull to sync" / "Let go to sync", uncovered by the pull itself so its width tracks the finger. */
@Composable
private fun PullLabel(pull: PullToRefreshState, armed: Boolean) {
    // Opens between 15% and 70% of the pull: the circle first moves, then stretches
    val reveal = { ((pull.pull() - 0.15f) / 0.55f).coerceIn(0f, 1f) }
    val visible by remember(pull) { derivedStateOf { reveal() > 0f } }
    if (!visible) return
    val slide = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    val size = MaterialTheme.motionScheme.fastSpatialSpec<IntSize>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Box(
        Modifier.clipToBounds().layout { measurable, constraints ->
            val label = measurable.measure(constraints)
            layout((label.width * reveal()).roundToInt(), label.height) { label.place(0, 0) }
        }.graphicsLayer { alpha = reveal() },
    ) {
        AnimatedContent(
            targetState = armed,
            transitionSpec = {
                val up = if (targetState) 1 else -1
                (slideInVertically(slide) { it * up } + fadeIn(effects)) togetherWith
                    (slideOutVertically(slide) { -it * up } + fadeOut(effects)) using SizeTransform(clip = false) { _, _ -> size }
            },
            label = "pullLabel",
        ) { ready -> PillText(if (ready) "Let go to sync" else "Pull to sync") }
    }
}

@Composable
private fun PillText(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 8.dp))
}
