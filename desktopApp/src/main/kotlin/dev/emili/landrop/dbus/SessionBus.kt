package dev.emili.landrop.dbus

import co.touchlab.kermit.Logger
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

private val log = Logger.withTag("DBus")

data class TrayAction(val label: String, val run: () -> Unit)

/**
 * Everything LanDrop does on the session bus: single instance, tray icon (StatusNotifierItem +
 * dbusmenu, the same mechanism Steam uses) and desktop notifications.
 */
class SessionBus private constructor(private val conn: DBusConnection) : AutoCloseable {

    companion object {
        /** `LANDROP_PROFILE=test` runs a separate instance (own bus name, data dir, port) for testing. */
        val PROFILE: String? = System.getenv("LANDROP_PROFILE")?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        val BUS_NAME = "dev.emili.LanDrop" + (PROFILE?.let { ".$it" } ?: "")
        private const val WATCHER = "org.kde.StatusNotifierWatcher"
        const val CONTROL_PATH = "/dev/emili/LanDrop"

        /** Null when there's no session bus (then the app just runs without tray/notifications). */
        fun connect(): SessionBus? = runCatching { SessionBus(DBusConnectionBuilder.forSessionBus().build()) }
            .onFailure { log.w(it) { "No session bus" } }
            .getOrNull()
    }

    /**
     * Claims the single-instance name and serves [control] on it. If another LanDrop owns the name,
     * returns that instance's remote [LanDropControl] instead (the caller forwards its request and exits).
     */
    fun claimSingleInstance(control: LanDropControl): LanDropControl? {
        try {
            conn.requestBusName(BUS_NAME)
        } catch (e: Exception) {
            return conn.getRemoteObject(BUS_NAME, CONTROL_PATH, LanDropControl::class.java)
        }
        conn.exportObject(CONTROL_PATH, control)
        return null
    }

    /**
     * Exports the tray icon and registers it with the StatusNotifierWatcher (GNOME's AppIndicator
     * extension). The watcher disappears while the screen is locked and may start after us at login,
     * so we re-register every time it (re)appears. Left click runs [onActivate]; menu = [actions] (null = separator).
     */
    fun showTray(onActivate: () -> Unit, actions: List<TrayAction?>): Boolean = try {
        val itemName = "org.kde.StatusNotifierItem-${ProcessHandle.current().pid()}-1"
        conn.requestBusName(itemName)
        conn.exportObject("/MenuBar", TrayMenu(actions))
        conn.exportObject("/StatusNotifierItem", TrayItem(onActivate))
        conn.addSigHandler(DBus.NameOwnerChanged::class.java) { signal ->
            if (signal.name == WATCHER && signal.newOwner.isNotEmpty()) register(itemName)
        }
        register(itemName)
        true
    } catch (e: Exception) {
        log.w(e) { "Tray export failed" }
        false
    }

    private fun register(itemName: String) {
        runCatching {
            conn.getRemoteObject(WATCHER, "/StatusNotifierWatcher", StatusNotifierWatcher::class.java)
                .RegisterStatusNotifierItem(itemName)
            log.i { "Tray icon registered" }
        }.onFailure { log.i { "No tray host yet (locked screen or extension not loaded); will register when it appears" } }
    }

    private val notificationActions = java.util.concurrent.ConcurrentHashMap<Long, Map<String, () -> Unit>>()
    @Volatile private var listening = false

    /**
     * Shows a desktop notification. [onClick] runs when the notification itself is clicked;
     * [buttons] are extra actions (label → action).
     */
    fun notify(summary: String, body: String, onClick: (() -> Unit)? = null, buttons: Map<String, () -> Unit> = emptyMap()) {
        runCatching {
            if (!listening) {
                listening = true
                conn.addSigHandler(Notifications.ActionInvoked::class.java) { signal ->
                    notificationActions.remove(signal.id.toLong())?.get(signal.actionKey)?.invoke()
                }
            }
            val keyed = buildMap {
                onClick?.let { put("default", it) }
                buttons.entries.forEachIndexed { i, (_, run) -> put("a$i", run) }
            }
            val actions = buildList {
                if (onClick != null) { add("default"); add("Open") }
                buttons.keys.forEachIndexed { i, label -> add("a$i"); add(label) }
            }
            val id = conn.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Notifications::class.java)
                .Notify("LanDrop", UInt32(0), "send-to-symbolic", summary, body, actions, mapOf("desktop-entry" to Variant("landrop")), -1)
            if (keyed.isNotEmpty()) notificationActions[id.toLong()] = keyed
        }.onFailure { log.w(it) { "Notification failed" } }
    }

    /** Opens the file manager with [file] selected. False if no file manager answers. */
    fun showInFolder(file: java.io.File): Boolean = runCatching {
        conn.getRemoteObject("org.freedesktop.FileManager1", "/org/freedesktop/FileManager1", FileManager1::class.java)
            .ShowItems(listOf(file.toURI().toString()), "")
    }.isSuccess

    override fun close() = runCatching { conn.close() }.let { }
}

private class TrayItem(private val onActivate: () -> Unit) : StatusNotifierItem {
    override fun getCategory() = "Communications"
    override fun getId() = "landrop"
    override fun getTitle() = "LanDrop" + (SessionBus.PROFILE?.let { " ($it)" } ?: "")
    override fun getStatus() = "Active"
    override fun getWindowId() = 0
    override fun getIconName() = "send-to-symbolic"
    override fun getIconThemePath() = ""
    override fun getAttentionIconName() = ""
    override fun getOverlayIconName() = ""
    override fun getItemIsMenu() = false
    override fun getMenu() = DBusPath("/MenuBar")
    override fun Activate(x: Int, y: Int) = onActivate()
    override fun SecondaryActivate(x: Int, y: Int) = onActivate()
    override fun ContextMenu(x: Int, y: Int) {}
    override fun Scroll(delta: Int, orientation: String) {}
    override fun getObjectPath() = "/StatusNotifierItem"
}

/** A static one-level menu. Item ids are list index + 1; 0 is the root. */
private class TrayMenu(private val actions: List<TrayAction?>) : DbusMenu {
    override fun getVersion() = UInt32(3)
    override fun getTextDirection() = "ltr"
    override fun getStatus() = "normal"

    private fun props(id: Int): Map<String, Variant<*>> {
        if (id == 0) return mapOf("children-display" to Variant("submenu"))
        val action = actions.getOrNull(id - 1)
        return if (action == null) mapOf("type" to Variant("separator"))
        else mapOf("label" to Variant(action.label), "enabled" to Variant(true), "visible" to Variant(true))
    }

    private fun node(id: Int, withChildren: Boolean): MenuLayout = MenuLayout(
        id, props(id),
        if (id == 0 && withChildren) actions.indices.map { Variant(node(it + 1, false), "(ia{sv}av)") } else emptyList(),
    )

    override fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>): Pair2<UInt32, MenuLayout> =
        Pair2(UInt32(1), node(parentId, recursionDepth != 0))

    override fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>) =
        (ids.ifEmpty { (0..actions.size).toList() }).map { MenuItemProperties(it, props(it)) }

    override fun GetProperty(id: Int, name: String): Variant<*> = props(id)[name] ?: Variant("")

    override fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32) {
        if (eventId == "clicked") actions.getOrNull(id - 1)?.run?.invoke()
    }

    override fun EventGroup(events: List<MenuEvent>): List<Int> {
        events.forEach { Event(it.id, it.eventId, it.data, it.timestamp) }
        return emptyList()
    }

    override fun AboutToShow(id: Int) = false
    override fun AboutToShowGroup(ids: List<Int>): Pair2<List<Int>, List<Int>> = Pair2(emptyList(), emptyList())
    override fun getObjectPath() = "/MenuBar"
}
