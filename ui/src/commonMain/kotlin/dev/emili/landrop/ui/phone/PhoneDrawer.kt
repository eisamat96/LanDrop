package dev.emili.landrop.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoDelete
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.db.AUTO_CLEAN_DAYS
import dev.emili.landrop.ui.formatTime
import dev.emili.landrop.ui.segmentShape

/** The paired desktop, as the drawer shows it. */
@Immutable
data class PhoneDevice(val name: String, val address: String?, val lastSeen: Long?, val pairedAt: Long)

@Composable
internal fun DrawerContent(
    device: PhoneDevice,
    autoClean: Boolean,
    canClear: Boolean,
    onSearch: () -> Unit,
    onSync: () -> Unit,
    onAutoClean: (Boolean) -> Unit,
    onUnpair: () -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxHeight().padding(horizontal = 16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 16.dp)) {
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(56.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Computer, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(device.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    device.address?.let {
                        Text(
                            it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FilledTonalIconButton(onClick = onSearch, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Search, "Search history") }
            }
            Spacer(Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SegmentRow(
                    0, 2, Icons.Default.Sync, "Sync now",
                    device.lastSeen?.let { "Last seen ${formatTime(it)}" } ?: "Paired ${formatTime(device.pairedAt)}",
                    Modifier.clickable(role = Role.Button, onClick = onSync),
                )
                SegmentRow(
                    1, 2, Icons.Default.AutoDelete, "Auto-clean", "Remove items after $AUTO_CLEAN_DAYS days",
                    Modifier.toggleable(autoClean, role = Role.Switch, onValueChange = onAutoClean),
                ) { Switch(checked = autoClean, onCheckedChange = null) }
            }
        }
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SegmentRow(
                0, 2, Icons.Default.LinkOff, "Unpair ${device.name}", "Paired ${formatTime(device.pairedAt)}",
                Modifier.clickable(role = Role.Button, onClick = onUnpair),
            )
            SegmentRow(
                1, 2, Icons.Default.DeleteSweep, "Clear history", null,
                Modifier.clickable(enabled = canClear, role = Role.Button, onClick = onClear),
                tint = MaterialTheme.colorScheme.error, enabled = canClear,
            )
        }
    }
}

/** A row of a segmented group: drawer entries and item options. */
@Composable
internal fun SegmentRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    title: String,
    subtitle: String?,
    interaction: Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {},
) {
    val shape = segmentShape(index == 0, index == count - 1)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = shape, modifier = Modifier.fillMaxWidth()) {
        Row(
            interaction.heightIn(min = 60.dp).alpha(if (enabled) 1f else 0.38f).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = if (tint == MaterialTheme.colorScheme.onSurface) MaterialTheme.colorScheme.onSurfaceVariant else tint)
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            trailing()
        }
    }
}
