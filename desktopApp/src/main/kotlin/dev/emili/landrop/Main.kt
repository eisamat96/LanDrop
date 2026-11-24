package dev.emili.landrop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import co.touchlab.kermit.Logger
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.emili.landrop.core.Protocol
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.dbus.LanDropControl
import dev.emili.landrop.dbus.SessionBus
import dev.emili.landrop.dbus.TrayAction
import dev.emili.landrop.ui.HistoryScreen
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.ui.MenuEntry
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

fun dataDir(): File {
    val base = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        ?: (System.getProperty("user.home") + "/.local/share")
    return File(base, "landrop" + (SessionBus.PROFILE?.let { "-$it" } ?: ""))
}

/** `~/Downloads/LanDrop` (XDG download dir; the Spanish locale calls it ~/Descargas). */
fun inboxDir(): File {
    System.getenv("LANDROP_INBOX")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    val xdg = runCatching {
        val p = ProcessBuilder("xdg-user-dir", "DOWNLOAD").start()
        p.inputStream.readBytes().decodeToString().trim().also { p.waitFor() }
    }.getOrNull()?.takeIf { it.isNotBlank() && it != System.getProperty("user.home") }
    return File(xdg ?: (System.getProperty("user.home") + "/Downloads"), "LanDrop")
}

private const val USAGE = """Usage: landrop [--hidden]
       landrop --send <text>          queue text for the phone
       landrop --send-file <path>...  queue files or folders (zipped) for the phone
       landrop --send-clipboard       queue the clipboard (text, link or copied files); bind it to a shortcut
       landrop --pair-link            print a one-time pairing link (for phones that can't scan)
       landrop --rotate-identity      new certificate; unpairs every phone (asks first)
       landrop --audit [--since 7d|12h|30m|all] [--ip <address>] [--event <name>] [--json]
                                      print the audit log (last 7 days by default)"""

fun main(args: Array<String>) {
    if ("--help" in args || "-h" in args) { println(USAGE); return }
    if ("--audit" in args) {
        val query = AuditQuery.parse(args.dropWhile { it != "--audit" }.drop(1))
        if (query == null) { System.err.println(USAGE); exitProcess(2) }
        query.lines(File(dataDir(), AUDIT_DIR)).forEach(::println)
        return
    }
    if ("--rotate-identity" in args) {
        print("This creates a new certificate and unpairs every phone. Continue? [y/N] ")
        if (readlnOrNull()?.trim()?.lowercase() != "y") { println("Nothing changed."); return }
    }
    val bus = SessionBus.connect()
    lateinit var app: DesktopApp
    val control = object : LanDropControl {
        override fun Show() = app.show()
        override fun SendText(text: String) = app.send(text)
        override fun SendFiles(paths: List<String>) = app.sendFiles(paths.map(::File))
        override fun SendClipboard() = app.sendClipboardWithNotice()
        override fun PairingLink(): String = app.pairingLink(app.pairing.start()).toUri()
        override fun RotateIdentity(): Boolean = runBlocking { app.rotateIdentity() }
        override fun getObjectPath() = SessionBus.CONTROL_PATH
    }
    val running = bus?.claimSingleInstance(control)
    val target = running ?: control
    val command = args.firstOrNull { it.startsWith("--") && it != "--hidden" }
    if (running != null) {
        if (!runCommand(target, command, args)) target.Show()
        bus.close()
        exitProcess(0)
    }
    val port = System.getenv("LANDROP_PORT")?.toIntOrNull() ?: Protocol.DEFAULT_PORT
    app = DesktopApp(dataDir(), inboxDir(), port, bus)
    app.windowVisible.value = "--hidden" !in args && command == null
    try {
        app.start()
    } catch (e: java.net.BindException) {
        System.err.println("LanDrop: port $port is in use (is LanDrop already running?)")
        exitProcess(1)
    }
    runCommand(target, command, args)

    val trayShown = bus?.showTray(
        onActivate = app::show,
        actions = listOf(
            TrayAction("Open LanDrop") { app.show() },
            TrayAction("Send clipboard to phone") { app.sendClipboardWithNotice() },
            TrayAction("Pair a phone…") { app.show(); app.pairingOpen.value = true },
            null,
            TrayAction("Quit") { app.quitRequested.value = true },
        ),
    ) == true
    if (!trayShown) app.windowVisible.value = true // no tray: never start invisible

    application {
        val visible by app.windowVisible.collectAsState()
        val quit by app.quitRequested.collectAsState()
        LaunchedEffect(quit) {
            if (quit) {
                app.stop()
                exitApplication()
            }
        }
        Window(
            onCloseRequest = { if (trayShown) app.windowVisible.value = false else app.quitRequested.value = true },
            visible = visible,
            title = "LanDrop" + (SessionBus.PROFILE?.let { " ($it)" } ?: ""),
            state = rememberWindowState(size = DpSize(560.dp, 760.dp)),
            onPreviewKeyEvent = { e ->
                // Ctrl+V with files copied in the file manager sends them; text paste stays with the text field
                if (e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.key == Key.V) {
                    val files = Clipboard.readFiles()
                    if (files.isNotEmpty()) { app.sendFiles(files); true } else false
                } else false
            },
        ) {
            LaunchedEffect(Unit) {
                debugScreenshots(window) { action ->
                    when (action) {
                        "pair" -> app.pairingOpen.value = true
                        "devices" -> app.devicesOpen.value = true
                        "show" -> app.show()
                        "hide" -> app.windowVisible.value = false
                    }
                }
            }
            LanDropTheme { DesktopScreen(app) }
        }
    }
}

/** Runs a CLI command against [control] (local or the running instance). False if there was none. */
private fun runCommand(control: LanDropControl, command: String?, args: Array<String>): Boolean {
    val rest = args.dropWhile { it != command }.drop(1)
    when (command) {
        null -> return false
        "--send" -> control.SendText(rest.joinToString(" ").ifBlank { System.`in`.readBytes().decodeToString() })
        "--send-file" -> control.SendFiles(rest.map { File(it).absolutePath })
        "--send-clipboard" -> control.SendClipboard()
        "--pair-link" -> println(control.PairingLink())
        "--rotate-identity" -> println(if (control.RotateIdentity()) "Identity renewed. Pair your phone again." else "Failed: nothing changed.")
        else -> { System.err.println(USAGE); exitProcess(2) }
    }
    return true
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopScreen(app: DesktopApp) {
    val items by app.db.items().observeAll().collectAsState(emptyList())
    val peers by app.db.peers().observeAll().collectAsState(emptyList())
    val message by app.message.collectAsState()
    val transfers by app.transfers.transfers.collectAsState()
    val pairingOpen by app.pairingOpen.collectAsState()
    val devicesOpen by app.devicesOpen.collectAsState()
    var dragging by remember { mutableStateOf(false) }

    val waiting = items.count { it.direction == Direction.OUT && !it.delivered }
    val auditError by app.audit.error.collectAsState()
    val identity by app.identityFlow.collectAsState()
    val banner = auditError ?: message ?: dev.emili.landrop.core.incomingBanner(transfers) ?: when {
        peers.isEmpty() -> "No phone paired yet. Click the QR icon to pair one."
        waiting > 0 -> "$waiting waiting for ${peers.last().name}: it picks them up when you open LanDrop there, tap the tile, or within ~15 min on Wi-Fi."
        identity.isWeak -> "This computer's certificate uses old cryptography. Renew it in Devices and settings (you'll pair the phone again)."
        else -> null
    }

    val dropTarget = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragging = true }
            override fun onExited(event: DragAndDropEvent) { dragging = false }
            override fun onEnded(event: DragAndDropEvent) { dragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                return when (val d = dropped(event.awtTransferable)) {
                    is Dropped.Files -> { app.sendFiles(d.files); true }
                    is Dropped.Text -> { app.send(d.text); true }
                    Dropped.Nothing -> false
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().dragAndDropTarget(shouldStartDragAndDrop = { true }, target = dropTarget)) {
        HistoryScreen(
            items = items,
            actions = app,
            targetName = peers.lastOrNull()?.name ?: "phone",
            banner = banner,
            busy = transfers.isNotEmpty(),
            transfers = transfers,
            topActions = {
                IconButton(onClick = { app.pairingOpen.value = true }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.QrCode2, "Pair a phone") }
            },
            menuItems = listOf(MenuEntry("Devices and settings", Icons.Default.Settings) { app.devicesOpen.value = true }),
        )
        if (dragging) {
            Box(
                Modifier.fillMaxSize().padding(12.dp).clip(RoundedCornerShape(32.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f))
                    .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(32.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(120.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Default.FileUpload, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onPrimary) }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "Drop to send to ${peers.lastOrNull()?.name ?: "the phone"}",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }

    if (pairingOpen) PairingDialog(app) { app.pairingOpen.value = false }
    if (devicesOpen) DevicesDialog(app, peers) { app.devicesOpen.value = false }
}

@Composable
private fun PairingDialog(app: DesktopApp, onDismiss: () -> Unit) {
    val link = remember { app.pairingLink(app.pairing.start()) }
    val qr = remember(link) { qrBitmap(link.toUri()) }
    var pairedWith by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.pairing.paired.collect { pairedWith = it } }
    val close = { app.pairing.cancel(); onDismiss() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (pairedWith == null) "Pair a phone" else "Paired") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    pairedWith != null -> Text("$pairedWith can now send and receive.")
                    link.hosts.isEmpty() -> Text("No local network address found. Connect to your Wi-Fi/LAN first.")
                    else -> {
                        Text("In LanDrop on the phone, tap \"Scan QR\". The code works once, for 5 minutes.")
                        Image(qr, "Pairing QR code", Modifier.size(280.dp).clip(RoundedCornerShape(24.dp)))
                        var copied by remember { mutableStateOf(false) }
                        OutlinedButton(onClick = { Clipboard.write(link.toUri()); copied = true }) {
                            Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp))
                            Text(if (copied) "  Copied" else "  Copy link", style = MaterialTheme.typography.labelLarge)
                        }
                        Text(
                            "For a phone that can't scan: paste the link in LanDrop's pairing screen.",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(if (pairedWith == null) "Cancel" else "Done") } },
    )
}

@Composable
private fun DevicesDialog(app: DesktopApp, peers: List<dev.emili.landrop.core.db.PeerEntity>, onDismiss: () -> Unit) {
    var autostart by remember { mutableStateOf(Autostart.enabled) }
    val currentName by app.name.collectAsState()
    var nameField by remember { mutableStateOf(currentName) }
    val identity by app.identityFlow.collectAsState()
    var confirmRenew by remember { mutableStateOf(false) }
    val close = { app.rename(nameField); onDismiss() }
    if (confirmRenew) {
        AlertDialog(
            onDismissRequest = { confirmRenew = false },
            title = { Text("Renew identity?") },
            text = { Text("Creates a new certificate and unpairs every phone. You'll scan a new QR right after. The old certificate is kept as a backup.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRenew = false
                    app.scope.launch { if (app.rotateIdentity()) { app.devicesOpen.value = false; app.pairingOpen.value = true } }
                }) { Text("Renew") }
            },
            dismissButton = { TextButton(onClick = { confirmRenew = false }) { Text("Cancel") } },
        )
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Devices and settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = nameField,
                    onValueChange = { nameField = it.take(64) },
                    label = { Text("This computer's name") },
                    placeholder = { Text(app.defaultName) },
                    supportingText = { Text("Shown on your phone; updates on its next sync") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (peers.isEmpty()) Text("No paired phones.")
                peers.forEach { peer ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(peer.name)
                            Text(
                                peer.lastSeen?.let { "Last seen ${dev.emili.landrop.ui.formatTime(it)}" } ?: "Never connected",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        TextButton(onClick = { app.unpair(peer) }) { Text("Unpair") }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Start at login (in the tray)")
                        if (Autostart.launcher == null) Text("Only available in the installed app", style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(
                        checked = autostart,
                        enabled = Autostart.launcher != null || autostart,
                        onCheckedChange = { Autostart.set(it); autostart = Autostart.enabled },
                    )
                }
                val autoClean by app.autoClean.collectAsState()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-clean history")
                        Text("Removes entries older than ${dev.emili.landrop.core.db.AUTO_CLEAN_DAYS} days; files stay on disk", style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(checked = autoClean, onCheckedChange = app::setAutoClean)
                }
                val wake by app.wakeEnabled.collectAsState()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Wake the phone")
                        Text(
                            if (app.wakeAvailable) "An empty ping through Google, so items arrive with the app closed" else "Needs $FCM_KEY in the data folder",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Switch(checked = wake && app.wakeAvailable, enabled = app.wakeAvailable, onCheckedChange = app::setWakeEnabled)
                }
                Text("Received files: ${app.inbox}", style = MaterialTheme.typography.labelSmall)
                Text("Port ${app.port} · ${identity.keyType} · certificate SHA-256", style = MaterialTheme.typography.labelSmall)
                SelectionContainer {
                    Text(identity.fingerprint.chunked(4).joinToString(" "), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirmRenew = true }) { Text("Renew identity") }
                    OutlinedButton(onClick = app::openAuditLog) { Text("Open audit log") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

private fun qrBitmap(text: String, size: Int = 560): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until size) for (y in 0 until size) image.setRGB(x, y, if (matrix[x, y]) 0x000000 else 0xFFFFFF)
    return image.toComposeImageBitmap()
}
