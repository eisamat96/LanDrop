package dev.emili.landrop.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.emili.landrop.ui.HistoryActions
import kotlinx.coroutines.launch

/** A bottom sheet of actions: [content] gets a `pick` that slides the sheet away, then runs the action. */
@Composable
internal fun ActionSheet(onDismiss: () -> Unit, content: @Composable (pick: (() -> Unit) -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf(false) } // a second tap while the sheet slides away does nothing
    fun pick(action: () -> Unit) {
        if (picked) return
        picked = true
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss(); action() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) { content(::pick) }
}

/** What the + button offers: everything that can be sent besides typed text. */
@Composable
internal fun AddSheet(targetName: String, actions: HistoryActions, onDismiss: () -> Unit) {
    ActionSheet(onDismiss) { pick -> AddSheetContent(targetName, actions, pick) }
}

@Composable
private fun AddSheetContent(targetName: String, actions: HistoryActions, pick: (() -> Unit) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        Text(
            "Send to $targetName", style = MaterialTheme.typography.titleMediumEmphasized,
            modifier = Modifier.padding(start = 8.dp, bottom = 16.dp),
        )
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tile = Modifier.weight(1f).fillMaxHeight()
            actions.attach?.let { attach ->
                Tile(
                    "Files", Icons.AutoMirrored.Filled.InsertDriveFile, MaterialShapes.Square.toShape(),
                    colors.secondaryContainer, colors.onSecondaryContainer, tile,
                ) { pick(attach) }
            }
            actions.attachFolder?.let { folder ->
                Tile(
                    "Folder (.zip)", Icons.Default.Folder, MaterialShapes.Clover4Leaf.toShape(),
                    colors.tertiaryContainer, colors.onTertiaryContainer, tile,
                ) { pick(folder) }
            }
            Tile(
                "Clipboard", Icons.Default.ContentPaste, MaterialShapes.Cookie9Sided.toShape(),
                colors.primaryContainer, colors.onPrimaryContainer, tile,
            ) { pick(actions::sendClipboard) }
        }
    }
}

@Composable
private fun Tile(label: String, icon: ImageVector, badge: Shape, container: Color, content: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = modifier) {
        Column(
            Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(56.dp).clip(badge).background(container), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(24.dp), tint = content)
            }
            Spacer(Modifier.height(10.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}
