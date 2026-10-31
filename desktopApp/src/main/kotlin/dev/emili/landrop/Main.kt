package dev.emili.landrop

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import co.touchlab.kermit.Logger
import dev.emili.landrop.core.Protocol
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.ui.StatusScreen
import java.io.File
import java.net.InetAddress

fun dataDir(): File {
    val base = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        ?: (System.getProperty("user.home") + "/.local/share")
    return File(base, "landrop")
}

fun main(args: Array<String>) {
    val identity = Identity.loadOrCreate(dataDir())
    val name = InetAddress.getLocalHost().hostName
    val port = System.getenv("LANDROP_PORT")?.toIntOrNull() ?: Protocol.DEFAULT_PORT
    val server = startServer(identity, port, name)
    Logger.i { "Listening on https://0.0.0.0:$port, fingerprint ${identity.fingerprint}" }

    application {
        var visible by remember { mutableStateOf("--hidden" !in args) }
        val quit = {
            server.stop(500, 1000)
            exitApplication()
        }
        Tray(
            icon = rememberVectorPainter(Icons.Default.SwapVert),
            tooltip = "LanDrop",
            onAction = { visible = true },
            menu = {
                Item("Open", onClick = { visible = true })
                Item("Quit", onClick = quit)
            },
        )
        Window(onCloseRequest = { visible = false }, visible = visible, title = "LanDrop") {
            LanDropTheme {
                StatusScreen(listOf("Listening on port $port", "Desktop: $name", "Fingerprint: ${identity.fingerprint}"))
            }
        }
    }
}
