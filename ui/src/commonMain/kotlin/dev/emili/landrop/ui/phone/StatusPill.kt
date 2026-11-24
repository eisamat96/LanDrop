package dev.emili.landrop.ui.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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

/** Floating status: a pill with the text when something changes, shrinking to a circle once it's old news. */
@Composable
internal fun StatusPill(status: PhoneStatus, state: StatusPillState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (status.tone) {
        StatusTone.Ok, StatusTone.Busy -> colors.secondaryContainer to colors.onSecondaryContainer
        StatusTone.Offline -> colors.surfaceContainerHighest to colors.onSurfaceVariant
        StatusTone.Problem -> colors.errorContainer to colors.onErrorContainer
    }
    val animatedContainer by animateColorAsState(container, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "pillContainer")
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntSize>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Surface(
        onClick = { state.open(); onClick() },
        shape = RoundedCornerShape(20.dp),
        color = animatedContainer,
        contentColor = content,
        shadowElevation = 4.dp,
        modifier = modifier.semantics {
            contentDescription = status.text
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Crossfade(status.tone, animationSpec = effects, label = "pillIcon") { tone ->
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when (tone) {
                        StatusTone.Busy -> LoadingIndicator(Modifier.size(24.dp), color = content)
                        StatusTone.Ok -> Icon(Icons.Default.Check, null, Modifier.size(20.dp))
                        StatusTone.Offline -> Icon(Icons.Default.CloudOff, null, Modifier.size(20.dp))
                        StatusTone.Problem -> Icon(Icons.Default.PriorityHigh, null, Modifier.size(20.dp))
                    }
                }
            }
            AnimatedContent(
                targetState = status.takeIf { state.expanded },
                // Progress ("42%") updates in place; only a different message animates
                contentKey = { if (it?.tone == StatusTone.Busy) StatusTone.Busy else it?.text },
                transitionSpec = {
                    fadeIn(effects) togetherWith fadeOut(effects) using SizeTransform(clip = true) { _, _ -> spatial }
                },
                contentAlignment = Alignment.CenterStart,
                label = "pillText",
            ) { shown ->
                if (shown != null) {
                    Text(
                        shown.text, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.widthIn(max = 280.dp).padding(start = 8.dp, end = 8.dp),
                    )
                }
            }
        }
    }
}
