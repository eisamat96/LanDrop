package dev.emili.landrop.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * One menu entry. [checked] non-null makes it a toggle (the menu stays open). [destructive] tints it
 * with the error color; put those in their own group.
 */
class MenuEntry(
    val label: String,
    val icon: ImageVector,
    val checked: Boolean? = null,
    val destructive: Boolean = false,
    val run: () -> Unit,
)

/**
 * Material 3 Expressive menu: each group is its own rounded block (groups are separated by a gap, not
 * a divider) and item shapes follow their position in the group.
 */
@Composable
fun GroupedMenu(expanded: Boolean, onDismiss: () -> Unit, groups: List<List<MenuEntry>>) {
    val shown = groups.filter { it.isNotEmpty() }
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismiss) {
        shown.forEachIndexed { g, entries ->
            if (g > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(g, shown.size)) {
                entries.forEachIndexed { i, e ->
                    val tint = if (e.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    val checked = e.checked
                    if (checked != null) {
                        DropdownMenuItem(
                            checked = checked,
                            onCheckedChange = { e.run() },
                            text = { Text(e.label) },
                            shapes = MenuDefaults.itemShape(i, entries.size),
                            leadingIcon = { Icon(e.icon, null) },
                            trailingIcon = { if (checked) Icon(Icons.Default.Check, null) },
                        )
                    } else {
                        DropdownMenuItem(
                            onClick = { onDismiss(); e.run() },
                            text = { Text(e.label, color = if (e.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
                            shape = MenuDefaults.itemShape(i, entries.size).shape,
                            leadingIcon = { Icon(e.icon, null, tint = tint) },
                        )
                    }
                }
            }
        }
    }
}
