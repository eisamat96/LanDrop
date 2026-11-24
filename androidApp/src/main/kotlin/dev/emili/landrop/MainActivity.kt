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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.sync.PairingException
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.ItemAction
import androidx.core.net.toUri
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.core.incomingBanner
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.ui.phone.PhoneDevice
import dev.emili.landrop.ui.phone.PhoneScreen
import dev.emili.landrop.ui.phone.PhoneStatus
import dev.emili.landrop.ui.phone.StatusTone
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import dev.emili.landrop.ui.formatTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** A pairing link that arrived as a landrop:// deep link. */
    private val incomingLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false // the screens draw their own scrim behind it
        handle(intent)
        // While LanDrop is on screen, hold a long-poll to the desktop so new items appear without a refresh
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { landrop.engine.watch { Sync.now(landrop) } }
        }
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

    /** Pairs with [raw] (QR / link), replacing any current pairing. Returns an error message or null. */
    private suspend fun pairWith(raw: String): String? {
        val app = landrop
        val link = PairingLink.parse(raw) ?: return "That isn't a LanDrop pairing code"
        if (!Permissions.localNetworkGranted(this)) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            return "LanDrop needs \"Local network\" access: allow it in App info → Permissions → Nearby devices"
        }
        return try {
            val name = app.engine.pair(link, app.deviceName, app.deviceId)
            Toast.makeText(this, "Paired with $name", Toast.LENGTH_SHORT).show()
            app.status.value = SyncStatus.Idle
            Sync.now(app)
            null
        } catch (e: PairingException) {
            e.message
        } catch (e: Exception) {
            "Pairing failed: ${e.message}"
        }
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
            else -> History(d as PeerEntity)
        }
    }

    @Composable
    private fun History(desktop: PeerEntity) {
        val desktopName = desktop.name
        val app = landrop
        val context = LocalContext.current
        val items by remember { app.db.items().observeAll() }.collectAsState(initial = emptyList())
        val status by app.status.collectAsState()
        val transfers by app.engine.transfers.transfers.collectAsState()
        var confirmUnpair by remember { mutableStateOf(false) }
        // A pairing link opened while already paired: confirm, then replace the pairing
        val deepLink by incomingLink.collectAsState()
        deepLink?.let { raw ->
            val newName = PairingLink.parse(raw)?.desktopName ?: "another desktop"
            AlertDialog(
                onDismissRequest = { incomingLink.value = null },
                icon = { Icon(Icons.Default.Link, null) },
                title = { Text("Pair with $newName?") },
                text = { Text("This replaces the pairing with $desktopName. History stays.") },
                confirmButton = {
                    TextButton(onClick = {
                        incomingLink.value = null
                        lifecycleScope.launch { pairWith(raw)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
                    }) { Text("Pair") }
                },
                dismissButton = { TextButton(onClick = { incomingLink.value = null }) { Text("Cancel") } },
            )
        }
        LaunchedEffect(desktopName) { ShareShortcut.update(app, desktopName) }
        val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) lifecycleScope.launch {
                Toast.makeText(context, "Zipping folder…", Toast.LENGTH_SHORT).show()
                val ok = withContext(kotlinx.coroutines.Dispatchers.IO) { Outgoing.folder(app, tree) }
                if (ok) Sync.now(app, manual = true) else Toast.makeText(context, "Couldn't read that folder", Toast.LENGTH_LONG).show()
            }
        }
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
                override val attachFolder: (() -> Unit) = { pickFolder.launch(null) }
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
        val receiving = incomingBanner(transfers)
        val pill = if (receiving != null) PhoneStatus(receiving, StatusTone.Busy) else when (val st = status) {
            SyncStatus.Syncing -> PhoneStatus("Syncing with $desktopName…", StatusTone.Busy)
            SyncStatus.Unreachable ->
                PhoneStatus("$desktopName not reachable. On another network? Items wait here until it is.", StatusTone.Offline)
            SyncStatus.Unauthorized ->
                PhoneStatus("$desktopName no longer accepts this phone. Unpair and scan a new QR.", StatusTone.Problem, pinned = true)
            SyncStatus.IdentityChanged -> PhoneStatus(
                "$desktopName's identity changed. If you renewed it there, unpair and scan a new QR. If not, don't.",
                StatusTone.Problem, pinned = true,
            )
            is SyncStatus.Failed -> PhoneStatus("Sync failed: ${st.message}", StatusTone.Problem)
            is SyncStatus.Synced -> PhoneStatus("Synced with $desktopName at ${formatTime(st.at)}", StatusTone.Ok)
            SyncStatus.Idle -> null
        }
        val autoClean by app.autoClean.collectAsState()
        PhoneScreen(
            items = items,
            actions = actions,
            device = PhoneDevice(desktopName, desktop.lastHost, desktop.lastSeen, desktop.pairedAt),
            status = pill,
            transfers = transfers,
            autoClean = autoClean,
            onAutoClean = { on ->
                app.setAutoClean(on)
                lifecycleScope.launch { app.runAutoClean() }
            },
            onSync = { Sync.now(app) }, // the pill shows the result, no toast needed
            onUnpair = { confirmUnpair = true },
        )
        if (confirmUnpair) {
            AlertDialog(
                onDismissRequest = { confirmUnpair = false },
                title = { Text("Unpair $desktopName?") },
                text = { Text("You'll need to scan a new QR on the desktop to pair again. History stays.") },
                confirmButton = {
                    TextButton(onClick = { confirmUnpair = false; lifecycleScope.launch { app.engine.unpair(); Push.forget(); app.status.value = SyncStatus.Idle } }) { Text("Unpair") }
                },
                dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
            )
        }
    }

    @Composable
    private fun PairScreen() {
        val scope = rememberCoroutineScope()
        var pasted by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val deepLink by incomingLink.collectAsState()

        fun pair(raw: String) {
            if (busy) return
            busy = true
            error = null
            scope.launch {
                error = pairWith(raw)
                busy = false
            }
        }

        LaunchedEffect(deepLink) { deepLink?.let { incomingLink.value = null; pair(it) } }
        LaunchedEffect(Unit) { ShareShortcut.update(this@MainActivity, null) } // unpaired: no share shortcut

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(32.dp))
                Box(
                    Modifier.size(160.dp).clip(MaterialShapes.Cookie12Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        LoadingIndicator(Modifier.size(72.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                    } else {
                        Icon(Icons.Default.QrCodeScanner, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Text("Pair with your computer", style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
                Text(
                    "On the desktop, open LanDrop and click the QR icon (or \"Pair a phone…\" in the tray), then scan it here. " +
                        "Both devices must be on the same network.",
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        error = null
                        CodeScanner.scan(this@MainActivity, onResult = ::pair, onError = { error = it })
                    },
                    enabled = !busy,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                    modifier = Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight).fillMaxWidth(),
                ) {
                    Icon(Icons.Default.QrCodeScanner, null, Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.MediumContainerHeight)))
                    Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(ButtonDefaults.MediumContainerHeight)))
                    Text("Scan QR", style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight))
                }
                Text("or", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = pasted, onValueChange = { pasted = it },
                    label = { Text("Paste the landrop://pair link") },
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                )
                OutlinedButton(
                    onClick = { pair(pasted) }, enabled = pasted.isNotBlank() && !busy,
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth(),
                ) { Text("Pair") }
                error?.let {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp)) {
                        Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }
    }
}
