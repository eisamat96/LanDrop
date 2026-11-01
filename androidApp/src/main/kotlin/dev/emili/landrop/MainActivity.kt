package dev.emili.landrop

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.emili.landrop.core.PairingLink
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.sync.PairingException
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.ItemAction
import androidx.core.net.toUri
import dev.emili.landrop.ui.HistoryScreen
import dev.emili.landrop.ui.LanDropTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import dev.emili.landrop.ui.formatTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** A pairing link that arrived as a landrop:// deep link. */
    private val incomingLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        setContent {
            val dynamic: ((Boolean) -> androidx.compose.material3.ColorScheme)? =
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    { dark -> if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this) }
                } else null
            LanDropTheme(dynamic = dynamic) { Root() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        Sync.now(this) // sync on open
    }

    private fun handle(intent: Intent?) {
        intent?.data?.takeIf { it.scheme == "landrop" }?.let { incomingLink.value = it.toString() }
    }

    @Composable
    private fun Root() {
        val app = landrop
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Permissions.LOCAL_NETWORK] == true) Sync.now(app)
        }
        LaunchedEffect(Unit) {
            Permissions.missing(this@MainActivity).takeIf { it.isNotEmpty() }?.let { permissions.launch(it.toTypedArray()) }
        }
        val desktop by remember { app.db.peers().observeAll().map { peers -> peers.firstOrNull() } }.collectAsState(initial = Unit)
        when (val d = desktop) {
            Unit -> Box(Modifier.fillMaxSize())
            null -> PairScreen()
            else -> History((d as dev.emili.landrop.core.db.PeerEntity).name)
        }
    }

    @Composable
    private fun History(desktopName: String) {
        val app = landrop
        val context = LocalContext.current
        val items by remember { app.db.items().observeAll() }.collectAsState(initial = emptyList())
        val status by app.status.collectAsState()
        val transfers by app.engine.transfers.transfers.collectAsState()
        var confirmUnpair by remember { mutableStateOf(false) }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) lifecycleScope.launch { Outgoing.uris(app, uris); Sync.now(app, manual = true) }
        }
        val actions = remember {
            object : HistoryActions {
                override fun send(text: String) { lifecycleScope.launch { Outgoing.text(app, text); Sync.now(app, manual = true) } }
                override fun sendClipboard() {
                    val clip = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                    val uri = clip?.uri
                    val text = clip?.coerceToText(context)?.toString()
                    when {
                        uri != null && uri.scheme == "content" -> lifecycleScope.launch { Outgoing.uris(app, listOf(uri)); Sync.now(app, manual = true) }
                        !text.isNullOrBlank() -> send(text)
                        else -> Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                    }
                }
                override val attach: (() -> Unit) = { pick.launch(arrayOf("*/*")) }
                override fun open(item: ItemEntity) = openItem(context, item)
                override fun copy(item: ItemEntity) = copyToClipboard(context, item.text.orEmpty())
                override fun delete(item: ItemEntity) {
                    lifecycleScope.launch { app.db.items().delete(item.id); app.files.thumbnailFile(item.id).delete() }
                }
                override fun clearAll() {
                    lifecycleScope.launch { app.db.items().deleteAll(); app.files.clearThumbnails() }
                }
                override fun thumbnail(item: ItemEntity): Any? = when {
                    item.direction == Direction.IN -> item.localPath?.toUri()
                    else -> app.files.thumbnailFile(item.id).takeIf { it.exists() }
                }
                override fun extraActions(item: ItemEntity): List<ItemAction> = listOfNotNull(
                    shareIntent(item)?.let { intent -> ItemAction("Share…", Icons.Default.Share) { startActivity(intent) } },
                )
            }
        }
        val banner = dev.emili.landrop.core.incomingBanner(transfers) ?: when (val s = status) {
            SyncStatus.Syncing -> "Syncing with $desktopName…"
            SyncStatus.Unreachable -> "$desktopName not reachable. On another network? Items wait here until it is."
            SyncStatus.Unauthorized -> "$desktopName no longer accepts this phone. Unpair and scan a new QR."
            is SyncStatus.Failed -> "Sync failed: ${s.message}"
            is SyncStatus.Synced -> "Synced with $desktopName at ${formatTime(s.at)}"
            SyncStatus.Idle -> null
        }
        HistoryScreen(
            items = items,
            actions = actions,
            targetName = desktopName,
            banner = banner,
            transfers = transfers,
            topActions = {
                IconButton(onClick = { Sync.now(app, manual = true) }) { Icon(Icons.Default.Sync, "Sync now") }
                var menu by remember { mutableStateOf(false) }
                val autoClean by app.autoClean.collectAsState()
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Auto-clean history (${dev.emili.landrop.core.db.AUTO_CLEAN_DAYS} days)") },
                        trailingIcon = { Checkbox(checked = autoClean, onCheckedChange = null) },
                        onClick = {
                            app.setAutoClean(!autoClean)
                            lifecycleScope.launch { app.runAutoClean() }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Unpair $desktopName") },
                        leadingIcon = { Icon(Icons.Default.LinkOff, null) },
                        onClick = { menu = false; confirmUnpair = true },
                    )
                }
            },
        )
        if (confirmUnpair) {
            AlertDialog(
                onDismissRequest = { confirmUnpair = false },
                title = { Text("Unpair $desktopName?") },
                text = { Text("You'll need to scan a new QR on the desktop to pair again. History stays.") },
                confirmButton = {
                    TextButton(onClick = { confirmUnpair = false; lifecycleScope.launch { app.engine.unpair(); app.status.value = SyncStatus.Idle } }) { Text("Unpair") }
                },
                dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
            )
        }
    }

    @Composable
    private fun PairScreen() {
        val app = landrop
        val scope = rememberCoroutineScope()
        var pasted by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val deepLink by incomingLink.collectAsState()

        fun pair(raw: String) {
            if (busy) return
            val link = PairingLink.parse(raw)
            if (link == null) { error = "That isn't a LanDrop pairing code"; return }
            if (!Permissions.localNetworkGranted(this@MainActivity)) {
                error = "LanDrop needs \"Local network\" access: allow it in App info → Permissions → Nearby devices"
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
                return
            }
            busy = true
            error = null
            scope.launch {
                try {
                    val name = app.engine.pair(link, app.deviceName, app.deviceId)
                    Toast.makeText(this@MainActivity, "Paired with $name", Toast.LENGTH_SHORT).show()
                    Sync.now(app)
                } catch (e: PairingException) {
                    error = e.message
                } catch (e: Exception) {
                    error = "Pairing failed: ${e.message}"
                } finally {
                    busy = false
                }
            }
        }

        LaunchedEffect(deepLink) { deepLink?.let { incomingLink.value = null; pair(it) } }

        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.safeDrawingPadding().padding(24.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("LanDrop", style = MaterialTheme.typography.headlineMedium)
                Text("On the desktop, open LanDrop and click the QR icon (or \"Pair a phone…\" in the tray). Then scan it here. Both devices must be on the same network.")
                Button(onClick = {
                    error = null
                    CodeScanner.scan(this@MainActivity, onResult = ::pair, onError = { error = it })
                }, enabled = !busy) { Text("Scan QR") }
                OutlinedTextField(
                    value = pasted, onValueChange = { pasted = it },
                    label = { Text("…or paste the landrop://pair link") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                )
                OutlinedButton(onClick = { pair(pasted) }, enabled = pasted.isNotBlank() && !busy) { Text("Pair") }
                if (busy) CircularProgressIndicator()
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
