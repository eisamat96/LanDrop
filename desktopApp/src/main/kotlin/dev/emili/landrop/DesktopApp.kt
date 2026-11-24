package dev.emili.landrop

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.PairingLink
import dev.emili.landrop.core.classifyText
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.LanDropDatabase
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.core.db.createDatabase
import dev.emili.landrop.core.formatSize
import dev.emili.landrop.core.linkUrl
import dev.emili.landrop.dbus.SessionBus
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.ItemAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.emili.landrop.core.db.autoClean
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetAddress
import java.net.URLConnection
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

const val AUDIT_DIR = "audit"

/** Google service account key for the wake ping; private like everything in the data dir. */
const val FCM_KEY = "fcm-key.json"

/** Desktop state and actions. UI and tray both call into this; all I/O runs on [scope] (IO). */
class DesktopApp(
    val dataDir: File,
    val inbox: File,
    val port: Int,
    val bus: SessionBus?,
) : HistoryActions {
    init { makePrivate(dataDir) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val audit = AuditLog(File(dataDir, AUDIT_DIR))
    private val identityState = MutableStateFlow(Identity.loadOrCreate(dataDir))
    val identityFlow: StateFlow<Identity> = identityState
    val identity: Identity get() = identityState.value
    val db: LanDropDatabase = createDatabase(File(dataDir, "landrop.db"))
    private val zips = File(dataDir, "zips").apply { mkdirs() }
    val pairing = PairingManager(audit = audit)
    private val settings = Settings(File(dataDir, "settings.properties"))
    val defaultName: String = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Desktop").substringBefore('.')
    /** Name shown on the phone; editable in Devices and settings. */
    val name = MutableStateFlow(settings["name"]?.takeIf { it.isNotBlank() } ?: defaultName)

    val windowVisible = MutableStateFlow(true)
    val pairingOpen = MutableStateFlow(false)
    val devicesOpen = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val quitRequested = MutableStateFlow(false)
    val transfers = dev.emili.landrop.core.TransferTracker()

    private val fcm = ServiceAccount.load(File(dataDir, FCM_KEY))?.let { FcmSender(it) }
    private val wakePing = fcm?.let { WakePing(db, it, audit) }
    /** There is a key to send wake pings with (`fcm-key.json` in the data dir). */
    val wakeAvailable: Boolean get() = wakePing != null
    val wakeEnabled = MutableStateFlow(settings["wake_ping"] != "false")

    /** Turning it off also forgets the phones' push tokens; they register again if it comes back on. */
    fun setWakeEnabled(on: Boolean) {
        wakeEnabled.value = on
        settings["wake_ping"] = on.toString()
        audit.event("push.setting", "on" to on)
        if (!on) scope.launch { db.peers().clearPushTokens() }
    }

    private lateinit var server: LanDropServer
    private var mdns = MdnsAdvertiser(name.value, port, identity.fingerprint)

    private fun launchServer(identity: Identity) = startServer(
        identity, port,
        ServerContext({ name.value }, db, pairing, inbox, onReceived = ::onReceived, transfers = transfers, audit = audit, wake = { wakePing?.takeIf { wakeEnabled.value } }),
    )

    fun start() {
        server = launchServer(identity)
        audit.event(
            "app.start", "version" to (System.getProperty("jpackage.app-version") ?: "dev"), "port" to port,
            "fingerprint" to identity.fingerprint, "key" to identity.keyType,
        )
        if (identity.isWeak) audit.event("identity.weak", "fingerprint" to identity.fingerprint, "key" to identity.keyType)
        mdns.start()
        wakePing?.start(scope) // no tokens are stored while it's off, so there is nobody to ping
        NautilusScript.install()
        // Delete a sent folder's zip as soon as the phone acks it (the waiting count drops)
        scope.launch { db.items().observeDeliverableOut().collect { runCatching { cleanZips() } } }
        scope.launch {
            while (true) {
                if (autoClean.value) runCatching { db.items().autoClean(System.currentTimeMillis()) }
                runCatching { cleanZips() }
                delay(6 * 60 * 60 * 1000L)
            }
        }
        Logger.i { "Listening on https://0.0.0.0:$port, fingerprint ${identity.fingerprint}" }
    }

    fun stop() {
        mdns.stop()
        runCatching { server.stop(300, 1000) }
        bus?.close()
        audit.event("app.stop")
        audit.close()
        db.close()
    }

    private val rotating = Mutex()

    /**
     * New certificate. Unpairs every phone (they pin the old one), so only the user starts it. Returns false,
     * with everything as it was, if the new identity couldn't be saved.
     */
    suspend fun rotateIdentity(): Boolean = rotating.withLock {
        val old = identity
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val fresh = try {
            Identity.rotate(dataDir, stamp)
        } catch (e: Exception) {
            Logger.w(e) { "Identity renewal failed" }
            audit.event("identity.failed", "error" to e::class.simpleName)
            flash("Couldn't renew the identity; nothing changed")
            return@withLock false
        }
        audit.event("identity.rotated", "old" to old.fingerprint, "new" to fresh.fingerprint, "key" to fresh.keyType)
        pairing.cancel()
        db.peers().all().forEach { peer ->
            db.peers().delete(peer)
            audit.event("unpair", "by" to "identity renewal", "peer" to peer.name, "peerId" to peer.id)
        }
        identityState.value = fresh
        mdns.stop()
        runCatching { server.stop(300, 1000) }
        var started = false
        for (attempt in 1..10) {
            started = runCatching { server = launchServer(fresh) }.onFailure { Logger.w(it) { "Server restart failed ($attempt)" } }.isSuccess
            if (started) break
            delay(500)
        }
        mdns = MdnsAdvertiser(name.value, port, fresh.fingerprint).also { it.start() }
        if (!started) flash("Identity renewed, but the server didn't restart: quit and open LanDrop")
        true
    }

    fun show() { windowVisible.value = true }

    /** Remove history older than 30 days (checked at start and every 6 h). */
    val autoClean = MutableStateFlow(settings["auto_clean"] == "true")

    fun setAutoClean(on: Boolean) {
        autoClean.value = on
        settings["auto_clean"] = on.toString()
        if (on) scope.launch { db.items().autoClean(System.currentTimeMillis()) }
    }

    /** Renames this computer; phones pick the new name up on their next sync. */
    fun rename(newName: String) {
        val clean = newName.trim().take(64)
        if (clean == name.value) return
        name.value = clean.ifEmpty { defaultName }
        settings["name"] = clean.ifEmpty { null }
        scope.launch {
            mdns.stop()
            mdns = MdnsAdvertiser(name.value, port, identity.fingerprint).also { it.start() }
        }
    }

    fun pairingLink(code: String) = PairingLink(lanAddresses().map { it.hostAddress }, port, identity.fingerprint, code, name.value)

    private suspend fun targetName(): String = db.peers().all().lastOrNull()?.name ?: "phone"

    private fun onReceived(item: ItemEntity) {
        val body = when (item.kind) {
            Kind.FILE -> "${item.fileName} (${formatSize(item.size ?: 0)}) saved to ${inbox.name}"
            else -> item.text.orEmpty().take(200)
        }
        val buttons = buildMap<String, () -> Unit> {
            when (item.kind) {
                Kind.FILE -> {
                    put("Open file") { open(item) }
                    put("Show in folder") { reveal(item) }
                }
                Kind.LINK -> put("Open link") { open(item) }
                Kind.TEXT -> put("Copy") { copy(item) }
            }
        }
        bus?.notify("From ${item.peer}", body, onClick = ::show, buttons = buttons)
    }

    override val enterSends get() = true

    override fun thumbnail(item: ItemEntity): Any? = item.localPath?.let(::File)?.takeIf { it.isFile }

    override fun extraActions(item: ItemEntity): List<ItemAction> = buildList {
        if (item.kind == Kind.FILE && item.localPath?.let { File(it).isFile } == true) {
            add(ItemAction("Show in folder", Icons.Default.FolderOpen) { reveal(item) })
        }
    }

    fun reveal(item: ItemEntity) {
        val file = item.localPath?.let(::File)?.takeIf { it.exists() } ?: return flash("File no longer exists")
        scope.launch { if (bus?.showInFolder(file) != true) xdgOpen(file.parentFile.absolutePath) }
    }

    private fun flash(text: String) {
        message.value = text
        scope.launch { delay(4000); if (message.value == text) message.value = null }
    }

    override fun send(text: String) {
        val t = text.trim().ifEmpty { return }
        scope.launch {
            val item = ItemEntity(UUID.randomUUID().toString(), System.currentTimeMillis(), Direction.OUT, classifyText(t), targetName(), text = t)
            db.items().insert(item)
            audit.event("text.queued", "peer" to item.peer, "item" to item.id, "kind" to item.kind.name, "length" to t.length)
        }
    }

    /** Folders are zipped into the data dir (`zips/<item id>.zip`, removed once delivered). Returns how many were queued. */
    suspend fun queueFiles(files: List<File>): Int {
        val target = targetName()
        var queued = 0
        files.forEach { f ->
            val id = UUID.randomUUID().toString()
            val item = when {
                f.isFile -> ItemEntity(
                    id, System.currentTimeMillis(), Direction.OUT, Kind.FILE, target,
                    fileName = f.name, mime = URLConnection.guessContentTypeFromName(f.name) ?: "application/octet-stream",
                    size = f.length(), localPath = f.absolutePath,
                )
                f.isDirectory -> {
                    flash("Zipping ${f.name}…")
                    val zip = File(zips, "$id.zip")
                    try {
                        zipFolder(f, zip)
                    } catch (e: Exception) {
                        zip.delete()
                        flash("Couldn't zip ${f.name}: ${e.message}")
                        return@forEach
                    }
                    ItemEntity(
                        id, System.currentTimeMillis(), Direction.OUT, Kind.FILE, target,
                        fileName = "${f.name}.zip", mime = "application/zip", size = zip.length(), localPath = zip.absolutePath,
                    )
                }
                else -> return@forEach
            }
            db.items().insert(item)
            audit.event("file.queued", "peer" to target, "item" to id, "name" to item.fileName, "path" to f.absolutePath, "size" to item.size)
            queued++
        }
        return queued
    }

    fun sendFiles(files: List<File>) { scope.launch { queueFiles(files) } }

    /** Zips of sent folders are only needed until the phone has them. */
    private suspend fun cleanZips() {
        zips.listFiles()?.forEach { z ->
            val item = db.items().get(z.nameWithoutExtension)
            if (item == null || item.delivered) z.delete()
        }
    }

    /** Super+Shift+V / `landrop --send-clipboard`: no window involved, so the result is a notification. */
    fun sendClipboardWithNotice() {
        scope.launch {
            val phone = targetName()
            val files = Clipboard.readFiles()
            val body = if (files.isNotEmpty()) {
                val n = queueFiles(files)
                if (n == 1) files.first().name else "$n items"
            } else {
                val text = Clipboard.readText()?.trim()
                if (text.isNullOrEmpty()) null else { send(text); text.take(120) }
            }
            if (body == null) bus?.notify("Clipboard is empty", "Copy text, a link or files first")
            else bus?.notify("Sent to $phone", body, onClick = ::show)
        }
    }

    override fun sendClipboard() {
        scope.launch {
            val files = Clipboard.readFiles()
            if (files.isNotEmpty()) return@launch sendFiles(files)
            val text = Clipboard.readText()
            if (text.isNullOrBlank()) flash("Clipboard is empty") else { send(text); flash("Clipboard queued for ${targetName()}") }
        }
    }

    override val attach: (() -> Unit) = {
        scope.launch {
            val chosen = pickFiles()
            if (chosen.isNotEmpty()) sendFiles(chosen)
        }
    }

    override val attachFolder: (() -> Unit) = {
        scope.launch { pickFolder()?.let { sendFiles(listOf(it)) } }
    }

    override fun open(item: ItemEntity) {
        when (item.kind) {
            Kind.TEXT -> copy(item)
            Kind.LINK -> xdgOpen(linkUrl(item.text.orEmpty()))
            Kind.FILE -> item.localPath?.let(::xdgOpen)
        }
    }

    override fun copy(item: ItemEntity) {
        val text = item.text ?: item.localPath ?: return
        scope.launch { Clipboard.write(text); flash("Copied") }
    }

    override fun delete(item: ItemEntity) { scope.launch {
        db.items().delete(item.id)
        audit.event("history.delete", "item" to item.id, "kind" to item.kind.name, "name" to item.fileName)
        cleanZips()
    } }

    override fun clearAll() { scope.launch {
        val count = db.items().observeAll().first().size
        db.items().deleteAll()
        audit.event("history.clear", "count" to count)
        cleanZips()
    } }

    fun unpair(peer: PeerEntity) { scope.launch {
        db.peers().delete(peer)
        audit.event("unpair", "by" to "desktop", "peer" to peer.name, "peerId" to peer.id)
    } }

    fun openAuditLog() {
        AuditLog.files(audit.dir).lastOrNull()?.let { xdgOpen(it.second.absolutePath) } ?: flash("The audit log is empty")
    }
}

/** GTK-native file chooser via the desktop portal would need more D-Bus; zenity/AWT is enough here. */
private fun pickFolder(): File? = runCatching {
    val p = ProcessBuilder("zenity", "--file-selection", "--directory", "--title=Send a folder to the phone")
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val out = p.inputStream.readBytes().decodeToString().trim()
    if (p.waitFor() == 0 && out.isNotEmpty()) File(out) else null
}.getOrNull()

private fun pickFiles(): List<File> {
    val zenity = runCatching {
        val p = ProcessBuilder("zenity", "--file-selection", "--multiple", "--separator=\n", "--title=Send to phone")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = p.inputStream.readBytes().decodeToString()
        if (p.waitFor() == 0) out.lines().filter { it.isNotBlank() }.map(::File) else emptyList()
    }.getOrNull()
    if (zenity != null) return zenity
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Send to phone", java.awt.FileDialog.LOAD).apply {
        isMultipleMode = true
        isVisible = true
    }
    return dialog.files.toList()
}
