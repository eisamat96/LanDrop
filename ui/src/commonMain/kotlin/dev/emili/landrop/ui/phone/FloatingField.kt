package dev.emili.landrop.ui.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The message field: + opens the attach sheet, send appears once there's something to send.
 * [enterSends] (desktop): Enter sends, Shift+Enter is a newline.
 */
@Composable
internal fun ComposerField(
    text: String,
    onTextChange: (String) -> Unit,
    placeholder: String,
    onAdd: () -> Unit,
    onSend: () -> Unit,
    enterSends: Boolean = false,
    fieldModifier: Modifier = Modifier,
) {
    FloatingField(
        text, onTextChange, placeholder, maxLines = 5,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        fieldModifier = fieldModifier.onPreviewKeyEvent { e ->
            if (enterSends && e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                onSend()
                true
            } else {
                false
            }
        },
        leading = {
            FilledTonalIconButton(
                onClick = onAdd,
                shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) { Icon(Icons.Default.Add, "Add files, a folder or the clipboard") }
        },
        trailing = {
            Appearing(text.isNotBlank()) {
                FilledIconButton(onClick = onSend, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.ArrowUpward, "Send") }
            }
        },
    )
}

/** The search screen's field: focused as soon as it appears. */
@Composable
internal fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    FloatingField(
        query, onQueryChange, "Search history", maxLines = 1,
        fieldModifier = Modifier.focusRequester(focus),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        leading = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        trailing = {
            Appearing(query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange(""); focus.requestFocus() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Close, "Clear search")
                }
            }
        },
    )
}

@Composable
private fun FloatingField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    maxLines: Int,
    keyboardOptions: KeyboardOptions,
    fieldModifier: Modifier = Modifier,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leading: @Composable RowScope.() -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceBright,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(2.dp), verticalAlignment = Alignment.Bottom) {
            leading()
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = style,
                singleLine = maxLines == 1,
                maxLines = maxLines,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = fieldModifier.weight(1f).semantics { contentDescription = placeholder },
                decorationBox = { inner ->
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                placeholder, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            trailing()
        }
    }
}

@Composable
private fun RowScope.Appearing(visible: Boolean, content: @Composable () -> Unit) {
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val scale = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val size = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntSize>()
    AnimatedVisibility(
        visible,
        enter = expandHorizontally(size) + scaleIn(scale, initialScale = 0.4f) + fadeIn(effects),
        exit = shrinkHorizontally(size) + scaleOut(scale, targetScale = 0.4f) + fadeOut(effects),
    ) { content() }
}
