package dev.emili.landrop

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals

class SharingTest {
    private class FakeTransfer(private val data: Map<DataFlavor, Any>) : Transferable {
        override fun getTransferDataFlavors() = data.keys.toTypedArray()
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in data
        override fun getTransferData(flavor: DataFlavor) = data.getValue(flavor)
    }

    @Test fun browserLinkDragFallsBackToText() {
        // A link dragged from a browser: uri-list maps to an empty file list, plus the URL as text
        val t = FakeTransfer(mapOf(DataFlavor.javaFileListFlavor to emptyList<File>(), DataFlavor.stringFlavor to "https://example.com\n"))
        assertEquals(Dropped.Text("https://example.com"), dropped(t))
    }

    @Test fun filesWinOverText() {
        val f = Files.createTempFile("drop", ".txt").toFile().apply { deleteOnExit() }
        val t = FakeTransfer(mapOf(DataFlavor.javaFileListFlavor to listOf(f), DataFlavor.stringFlavor to f.path))
        assertEquals(Dropped.Files(listOf(f)), dropped(t))
    }

    @Test fun nothingUsable() = assertEquals(Dropped.Nothing, dropped(FakeTransfer(mapOf(DataFlavor.stringFlavor to "  "))))

    @Test fun zipKeepsFolderStructure() {
        val root = Files.createTempDirectory("zipt").toFile()
        val dir = File(root, "Photos").apply { mkdirs() }
        File(dir, "a.txt").writeText("A")
        File(dir, "sub").mkdirs(); File(dir, "sub/b.txt").writeText("BB")
        val out = File(root, "out.zip")
        zipFolder(dir, out)
        ZipFile(out).use { z ->
            assertEquals(setOf("Photos/a.txt", "Photos/sub/b.txt"), z.entries().toList().map { it.name }.toSet())
            assertEquals("BB", z.getInputStream(z.getEntry("Photos/sub/b.txt")).readBytes().decodeToString())
        }
        root.deleteRecursively()
    }
}
