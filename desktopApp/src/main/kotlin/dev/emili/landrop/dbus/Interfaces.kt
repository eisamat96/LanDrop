@file:Suppress("FunctionName", "unused")

package dev.emili.landrop.dbus

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.annotations.DBusBoundProperty
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

// D-Bus method names are part of the protocol, hence the capitalized Kotlin names.

/** https://www.freedesktop.org/wiki/Specifications/StatusNotifierItem/ (what GNOME's AppIndicator extension shows). */
@DBusInterfaceName("org.kde.StatusNotifierItem")
interface StatusNotifierItem : DBusInterface {
    @DBusBoundProperty(name = "Category") fun getCategory(): String
    @DBusBoundProperty(name = "Id") fun getId(): String
    @DBusBoundProperty(name = "Title") fun getTitle(): String
    @DBusBoundProperty(name = "Status") fun getStatus(): String
    @DBusBoundProperty(name = "WindowId") fun getWindowId(): Int
    @DBusBoundProperty(name = "IconName") fun getIconName(): String
    @DBusBoundProperty(name = "IconThemePath") fun getIconThemePath(): String
    @DBusBoundProperty(name = "AttentionIconName") fun getAttentionIconName(): String
    @DBusBoundProperty(name = "OverlayIconName") fun getOverlayIconName(): String
    @DBusBoundProperty(name = "ItemIsMenu") fun getItemIsMenu(): Boolean
    @DBusBoundProperty(name = "Menu") fun getMenu(): DBusPath

    fun Activate(x: Int, y: Int)
    fun SecondaryActivate(x: Int, y: Int)
    fun ContextMenu(x: Int, y: Int)
    fun Scroll(delta: Int, orientation: String)
}

@DBusInterfaceName("org.kde.StatusNotifierWatcher")
interface StatusNotifierWatcher : DBusInterface {
    fun RegisterStatusNotifierItem(service: String)
}

/** The menu protocol AppIndicator hosts read (libdbusmenu). */
@DBusInterfaceName("com.canonical.dbusmenu")
@JvmSuppressWildcards
interface DbusMenu : DBusInterface {
    @DBusBoundProperty(name = "Version") fun getVersion(): UInt32
    @DBusBoundProperty(name = "TextDirection") fun getTextDirection(): String
    @DBusBoundProperty(name = "Status") fun getStatus(): String

    fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>): Pair2<UInt32, MenuLayout>
    fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>): List<MenuItemProperties>
    fun GetProperty(id: Int, name: String): Variant<*>
    fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32)
    fun EventGroup(events: List<MenuEvent>): List<Int>
    fun AboutToShow(id: Int): Boolean
    fun AboutToShowGroup(ids: List<Int>): Pair2<List<Int>, List<Int>>
}

@JvmSuppressWildcards
class MenuLayout(
    @field:Position(0) @JvmField val id: Int,
    @field:Position(1) @JvmField val properties: Map<String, Variant<*>>,
    @field:Position(2) @JvmField val children: List<Variant<*>>,
) : Struct()

@JvmSuppressWildcards
class MenuItemProperties(
    @field:Position(0) @JvmField val id: Int,
    @field:Position(1) @JvmField val properties: Map<String, Variant<*>>,
) : Struct()

class MenuEvent(
    @field:Position(0) @JvmField val id: Int,
    @field:Position(1) @JvmField val eventId: String,
    @field:Position(2) @JvmField val data: Variant<*>,
    @field:Position(3) @JvmField val timestamp: UInt32,
) : Struct()

/** dbus-java reads multi-value return signatures from a generic Tuple's type arguments. */
class Pair2<A, B>(
    @field:Position(0) @JvmField val first: A,
    @field:Position(1) @JvmField val second: B,
) : Tuple()

@DBusInterfaceName("org.freedesktop.Notifications")
@JvmSuppressWildcards
interface Notifications : DBusInterface {
    fun Notify(
        appName: String, replacesId: UInt32, appIcon: String, summary: String, body: String,
        actions: List<String>, hints: Map<String, Variant<*>>, expireTimeout: Int,
    ): UInt32

    /** Emitted when the user clicks a notification ("default") or one of its action buttons. */
    class ActionInvoked(path: String, @JvmField val id: UInt32, @JvmField val actionKey: String) : DBusSignal(path, id, actionKey)
}

/** Nautilus (and other file managers): open the folder with the file selected. */
@DBusInterfaceName("org.freedesktop.FileManager1")
@JvmSuppressWildcards
interface FileManager1 : DBusInterface {
    fun ShowItems(uris: List<String>, startupId: String)
}

/** Single-instance hook and CLI: a second `landrop` process forwards its request to the running one. */
@DBusInterfaceName("dev.emili.LanDrop")
@JvmSuppressWildcards
interface LanDropControl : DBusInterface {
    fun Show()
    fun SendText(text: String)
    fun SendFiles(paths: List<String>)
    /** Sends whatever is on the clipboard (text, link or copied files) and shows a notification. */
    fun SendClipboard()
    /** Starts a pairing window (5 min, single use) and returns the landrop://pair link. */
    fun PairingLink(): String
    /** New certificate; unpairs every phone. False if it failed and nothing changed. */
    fun RotateIdentity(): Boolean
}
