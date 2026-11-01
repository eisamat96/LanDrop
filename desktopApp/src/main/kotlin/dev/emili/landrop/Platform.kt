package dev.emili.landrop

import co.touchlab.kermit.Logger
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.util.concurrent.TimeUnit

private val wayland = !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()

/** Clipboard access. On Wayland, wl-clipboard works without window focus (needed for the tray action). */
object Clipboard {
    fun readText(): String? {
        if (wayland) {
            run("wl-paste", "--no-newline", "--type", "text")?.let { return it }
        }
        return runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
        }.getOrNull()
    }

    /** Files copied in the file manager (text/uri-list). */
    fun readFiles(): List<File> {
        val uris = if (wayland) run("wl-paste", "--no-newline", "--type", "text/uri-list") else null
        if (uris != null) {
            return uris.lines().map { it.trim() }.filter { it.startsWith("file://") }
                // Proper URIs are %-encoded; some apps put raw paths (spaces etc.) after file://
                .map { runCatching { File(java.net.URI(it)) }.getOrElse { _ -> File(it.removePrefix("file://")) } }
                .filter { it.exists() }
        }
        @Suppress("UNCHECKED_CAST")
        return runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.javaFileListFlavor) as List<File>
        }.getOrDefault(emptyList()).filter { it.exists() }
    }

    fun write(text: String) {
        if (wayland && runCatching {
                val p = ProcessBuilder("wl-copy").redirectErrorStream(true).start()
                p.outputStream.use { it.write(text.toByteArray()) }
                p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
        ) return
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    private fun run(vararg cmd: String): String? = runCatching {
        val p = ProcessBuilder(*cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = p.inputStream.readBytes().decodeToString()
        if (p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0) out else null
    }.getOrNull()
}

/** Opens a file or http(s) URL with the user's default app. No shell involved. */
fun xdgOpen(target: String) {
    val ok = target.startsWith("https://") || target.startsWith("http://") || File(target).exists()
    if (!ok) return
    runCatching { ProcessBuilder("xdg-open", target).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }
        .onFailure { Logger.w(it) { "xdg-open failed" } }
}

/** Login autostart via ~/.config/autostart. Only possible from the installed package (jpackage launcher). */
object Autostart {
    private val file = File(System.getProperty("user.home"), ".config/autostart/landrop.desktop")
    val launcher: String? get() = System.getProperty("jpackage.app-path")?.takeIf { File(it).canExecute() }
    val enabled get() = file.exists()

    fun set(on: Boolean) {
        if (!on) { file.delete(); return }
        val exec = launcher ?: return
        file.parentFile.mkdirs()
        file.writeText(
            """
            [Desktop Entry]
            Type=Application
            Name=LanDrop
            Comment=Receive and send items to the phone
            Exec="$exec" --hidden
            Icon=send-to-symbolic
            X-GNOME-Autostart-enabled=true
            """.trimIndent() + "\n",
        )
    }
}

/**
 * History, settings and the identity are only for this user: data dir 700, its files 600. SQLite
 * creates the -wal/-shm files with the database's own permissions, so they follow.
 */
fun makePrivate(dir: File) {
    runCatching {
        dir.mkdirs()
        java.nio.file.Files.setPosixFilePermissions(dir.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        dir.listFiles()?.filter { it.isFile }?.forEach {
            java.nio.file.Files.setPosixFilePermissions(it.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }
    }
}
