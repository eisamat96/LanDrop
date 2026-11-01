package dev.emili.landrop

import java.io.File
import java.util.Properties

/** Small key/value settings file in the data dir. */
class Settings(private val file: File) {
    private val props = Properties().apply { if (file.isFile) file.inputStream().use { load(it) } }

    operator fun get(key: String): String? = synchronized(this) { props.getProperty(key) }

    operator fun set(key: String, value: String?) = synchronized(this) {
        if (value == null) props.remove(key) else props.setProperty(key, value)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { props.store(it, "LanDrop settings") }
        tmp.renameTo(file)
    }
}
