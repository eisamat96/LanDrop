package dev.emili.landrop

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zips [dir] into [out], entries under "<dir name>/…" so it unpacks into one folder. */
fun zipFolder(dir: File, out: File) {
    ZipOutputStream(out.outputStream().buffered()).use { zip ->
        zip.setLevel(Deflater.BEST_SPEED) // photos/videos are already compressed; favour speed
        dir.walkTopDown().maxDepth(64).filter { it.isFile }.forEach { f ->
            zip.putNextEntry(ZipEntry(dir.name + "/" + f.relativeTo(dir).invariantSeparatorsPath))
            f.inputStream().use { it.copyTo(zip, 64 * 1024) }
            zip.closeEntry()
        }
    }
}

/** What a drag and drop carried. */
sealed interface Dropped {
    data class Files(val files: List<File>) : Dropped
    data class Text(val text: String) : Dropped
    data object Nothing : Dropped
}

/**
 * Files (and folders) win; otherwise text. Browsers dragging a link also offer text/uri-list, which AWT
 * reports as a file list with no local files in it, so an empty file list falls through to the text.
 */
fun dropped(t: Transferable): Dropped {
    if (t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
        @Suppress("UNCHECKED_CAST")
        val files = runCatching { t.getTransferData(DataFlavor.javaFileListFlavor) as List<File> }.getOrDefault(emptyList())
            .filter { it.exists() }
        if (files.isNotEmpty()) return Dropped.Files(files)
    }
    if (t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
        val text = runCatching { t.getTransferData(DataFlavor.stringFlavor) as String }.getOrNull()?.trim()
        if (!text.isNullOrEmpty()) return Dropped.Text(text)
    }
    return Dropped.Nothing
}

/** "Send to phone" in Nautilus' right-click → Scripts menu. Only for the installed app (needs a stable path). */
object NautilusScript {
    private val file = File(System.getProperty("user.home"), ".local/share/nautilus/scripts/Send to phone")

    fun install() {
        val exec = Autostart.launcher ?: return
        val content = """
            #!/bin/sh
            # Added by LanDrop: right-click files or folders → Scripts → Send to phone
            exec "$exec" --send-file "${'$'}@"
        """.trimIndent() + "\n"
        if (file.isFile && file.readText() == content) return
        runCatching {
            file.parentFile.mkdirs()
            file.writeText(content)
            file.setExecutable(true)
        }
    }
}
