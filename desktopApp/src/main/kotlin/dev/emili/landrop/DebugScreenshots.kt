package dev.emili.landrop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities
import java.awt.Container
import java.awt.Window
import java.io.File

/**
 * Debug aid for agents: when LANDROP_SHOT_DIR is set, writing `<dir>/trigger` saves the
 * window's current frame as `<dir>/<name>.png` (name = trigger contents, or shot-N). Works on
 * Wayland, where X11 capture tools can't see the window. Synthetic OS input doesn't reach Wayland
 * windows either, so the trigger also drives the UI (keys only arrive while the window has OS focus):
 * - `nav:<action>` runs [onNavigate] (e.g. nav:pair, nav:devices, nav:show)
 * - `click:<x>,<y>` clicks at window coordinates (as in the screenshots)
 * - `move:<x>,<y>` moves the pointer there (e.g. to reveal auto-hidden controls)
 * - `scroll:<x>,<y>,<notches>` turns the mouse wheel there (positive scrolls down)
 * - `key:<VK name>` presses a key, e.g. `key:SPACE`, `key:ESCAPE`, `key:shift+SLASH`, `key:ctrl+F`
 * - `type:<text>` types text into the focused field
 * - `close` closes the window like its close button
 */
suspend fun debugScreenshots(window: Window, onNavigate: (String) -> Unit = {}) {
    val dir = System.getenv("LANDROP_SHOT_DIR")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
    dir.mkdirs()
    val trigger = File(dir, "trigger")
    var n = 0
    while (true) {
        delay(300)
        val name = withContext(Dispatchers.IO) {
            if (!trigger.exists()) return@withContext null
            trigger.readText().trim().ifEmpty { "shot-${++n}" }.also { trigger.delete() }
        } ?: continue
        when {
            name.startsWith("nav:") -> { onNavigate(name.removePrefix("nav:")); continue }
            name.startsWith("click:") -> { findSkiaLayer(window)?.let { click(it, name.removePrefix("click:")) }; continue }
            name.startsWith("move:") -> { findSkiaLayer(window)?.let { click(it, name.removePrefix("move:"), moveOnly = true) }; continue }
            name.startsWith("scroll:") -> { findSkiaLayer(window)?.let { scroll(it, name.removePrefix("scroll:")) }; continue }
            name == "close" -> { SwingUtilities.invokeLater { window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING)) }; continue }
            name.startsWith("key:") -> { pressKey(window, name.removePrefix("key:")); continue }
            name.startsWith("type:") -> { typeText(window, name.removePrefix("type:")); continue }
        }
        // Called from a LaunchedEffect, so this already runs on the Swing thread
        delay(150)
        val bitmap = findSkiaLayer(window)?.screenshot() ?: continue
        val data = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG) ?: continue
        withContext(Dispatchers.IO) { File(dir, "$name.png").writeBytes(data.bytes) }
    }
}

// Moves first (twice, so Compose sees a Move rather than just Enter) and waits a few frames, like a
// real pointer would, so hover-revealed controls exist before the press lands
private suspend fun click(target: Component, coords: String, moveOnly: Boolean = false) {
    val (x, y) = coords.split(',').map { it.trim().toInt() }
    val c = SwingUtilities.getDeepestComponentAt(target, x, y) ?: target
    val p = SwingUtilities.convertPoint(target, x, y, c)
    fun send(id: Int, px: Int = p.x) {
        val pressed = id == MouseEvent.MOUSE_PRESSED
        val hover = id == MouseEvent.MOUSE_MOVED || id == MouseEvent.MOUSE_ENTERED
        val button = if (hover) MouseEvent.NOBUTTON else MouseEvent.BUTTON1
        val count = if (hover) 0 else 1
        val event = MouseEvent(c, id, System.currentTimeMillis(), if (pressed) InputEvent.BUTTON1_DOWN_MASK else 0, px, p.y, count, false, button)
        // Never dispatch from inside Compose's frame dispatcher: re-entering it crashes the app
        SwingUtilities.invokeLater { c.dispatchEvent(event) }
    }
    // The real pointer may be outside the window: enter first or Compose ignores the moves
    send(MouseEvent.MOUSE_ENTERED, p.x - 1)
    send(MouseEvent.MOUSE_MOVED, p.x - 1)
    delay(50)
    send(MouseEvent.MOUSE_MOVED)
    if (moveOnly) return
    delay(250)
    send(MouseEvent.MOUSE_PRESSED)
    delay(60)
    send(MouseEvent.MOUSE_RELEASED)
    send(MouseEvent.MOUSE_CLICKED)
}

private fun scroll(target: Component, spec: String) {
    val (x, y, notches) = spec.split(',').map { it.trim().toInt() }
    val c = SwingUtilities.getDeepestComponentAt(target, x, y) ?: target
    val p = SwingUtilities.convertPoint(target, x, y, c)
    SwingUtilities.invokeLater {
        c.dispatchEvent(
            MouseWheelEvent(c, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, p.x, p.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, notches),
        )
    }
}

private fun focusTarget(window: Window): Component =
    KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: findSkiaLayer(window) ?: window

private fun pressKey(window: Window, spec: String) {
    val parts = spec.split('+')
    val held = parts.dropLast(1).map { it.lowercase() }
    val code = KeyEvent::class.java.getField("VK_" + parts.last().uppercase()).getInt(null)
    var mods = 0
    if ("shift" in held) mods = mods or InputEvent.SHIFT_DOWN_MASK
    if ("ctrl" in held) mods = mods or InputEvent.CTRL_DOWN_MASK
    val c = focusTarget(window)
    val now = System.currentTimeMillis()
    SwingUtilities.invokeLater {
        c.dispatchEvent(KeyEvent(c, KeyEvent.KEY_PRESSED, now, mods, code, KeyEvent.CHAR_UNDEFINED))
        c.dispatchEvent(KeyEvent(c, KeyEvent.KEY_RELEASED, now, mods, code, KeyEvent.CHAR_UNDEFINED))
    }
}

private fun typeText(window: Window, text: String) {
    val c = focusTarget(window)
    val now = System.currentTimeMillis()
    SwingUtilities.invokeLater {
        text.forEach { ch -> c.dispatchEvent(KeyEvent(c, KeyEvent.KEY_TYPED, now, 0, KeyEvent.VK_UNDEFINED, ch)) }
    }
}

private fun findSkiaLayer(c: Component): SkiaLayer? {
    if (c is SkiaLayer) return c
    if (c is Container) c.components.forEach { child -> findSkiaLayer(child)?.let { return it } }
    return null
}
