package dev.emili.landrop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.Transfer
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.ui.HistoryActions
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.ui.desktop.DesktopScreen
import dev.emili.landrop.ui.phone.PhoneDevice
import dev.emili.landrop.ui.phone.PhoneScreen
import java.io.File
import kotlin.test.Test
import org.jetbrains.skia.EncodedImageFormat

/** Renders the README screenshots (sample data, never real history) into $SHOTS_OUT; does nothing without it. */
class ReadmeShots {
    private object NoActions : HistoryActions {
        override val enterSends get() = true
        override fun send(text: String) {}
        override fun sendClipboard() {}
        override val attach: (() -> Unit) = {}
        override fun open(item: ItemEntity) {}
        override fun copy(item: ItemEntity) {}
        override fun delete(item: ItemEntity) {}
        override fun clearAll() {}
    }

    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private val day = 24 * 60 * min

    private fun items(peer: String, flip: Boolean): List<ItemEntity> {
        fun dir(out: Boolean) = if (out != flip) Direction.OUT else Direction.IN
        return listOf(
            ItemEntity("1", now - day - 190 * min, dir(false), Kind.LINK, peer, text = "https://kotlinlang.org/docs/multiplatform.html", delivered = true),
            ItemEntity("2", now - day - 120 * min, dir(true), Kind.TEXT, peer, text = "Wi-Fi password for the guest network: blue-otter-42", delivered = true),
            ItemEntity("3", now - 95 * min, dir(false), Kind.FILE, peer, fileName = "boarding-pass.pdf", mime = "application/pdf", size = 184_000, delivered = true),
            ItemEntity("4", now - 60 * min, dir(true), Kind.TEXT, peer, text = "Remember to buy oat milk and coffee beans", delivered = true),
            ItemEntity("5", now - 20 * min, dir(false), Kind.FILE, peer, fileName = "IMG_2041.jpg", mime = "image/jpeg", size = 3_400_000, delivered = true),
            ItemEntity("6", now - 3 * min, dir(true), Kind.FILE, peer, fileName = "slides-final.zip", mime = "application/zip", size = 24_800_000),
        )
    }

    private fun shot(name: String, w: Int, h: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
        val out = File(System.getenv("SHOTS_OUT") ?: return).apply { mkdirs() }
        ImageComposeScene(w, h, Density(2f), content = content).use { scene ->
            scene.render(0)
            scene.render(2_000_000_000)
            val png = scene.render(4_000_000_000).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "$name.png").writeBytes(png)
        }
    }

    @Test fun render() {
        val transfers = mapOf("6" to Transfer("6", "slides-final.zip", 0.62f, incoming = false))
        for (dark in listOf(false, true)) {
            val suffix = if (dark) "dark" else "light"
            shot("desktop-$suffix", 1440, 1640) {
                LanDropTheme(dark = dark) { DesktopScreen(items("Pixel", flip = false), NoActions, "Pixel", null, transfers, {}, {}) }
            }
            shot("phone-$suffix", 824, 1784) {
                LanDropTheme(dark = dark) {
                    PhoneScreen(
                        items("my-desktop", flip = true), NoActions, PhoneDevice("my-desktop", "192.168.1.20", now, now - 30 * day),
                        null, emptyMap(), autoClean = false, onAutoClean = {}, onSync = {}, onUnpair = {},
                    )
                }
            }
        }
    }
}
