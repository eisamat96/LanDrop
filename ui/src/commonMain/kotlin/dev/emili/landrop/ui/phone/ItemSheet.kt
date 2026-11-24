package dev.emili.landrop.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.emili.landrop.core.Transfer
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.ItemSummary
import dev.emili.landrop.ui.itemOptions

/** One item's options: the item on top, what can be done with it below. */
@Composable
internal fun ItemSheet(item: ItemEntity, actions: HistoryActions, transfer: Transfer?, onDismiss: () -> Unit) {
    ActionSheet(onDismiss) { pick ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) { ItemSummary(item, actions, transfer, Modifier.padding(16.dp)) }
            itemOptions(item, actions).filter { it.isNotEmpty() }.forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    group.forEachIndexed { i, option ->
                        SegmentRow(
                            i, group.size, option.icon, option.label, null,
                            Modifier.clickable(role = Role.Button) { pick(option.run) },
                            tint = if (option.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
