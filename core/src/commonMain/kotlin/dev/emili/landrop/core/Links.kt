package dev.emili.landrop.core

private val URL = Regex("^(https?://|www\\.)\\S+$", RegexOption.IGNORE_CASE)

/** A text that is exactly one URL is a LINK (one tap opens it); anything else is TEXT. */
fun classifyText(text: String): Kind = if (URL.matches(text.trim())) Kind.LINK else Kind.TEXT

fun linkUrl(text: String): String = text.trim().let { if (it.startsWith("www.", ignoreCase = true)) "https://$it" else it }

fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes / 102.4).toLong() / 10.0} KB"
    bytes < 1024L * 1024 * 1024 -> "${(bytes / (1024 * 102.4)).toLong() / 10.0} MB"
    else -> "${(bytes / (1024 * 1024 * 102.4)).toLong() / 10.0} GB"
}

/**
 * Longest file name we write, in UTF-8 bytes. Linux allows 255 bytes per name; the rest leaves room for the
 * " (n)" that `freeName` adds to duplicates.
 */
const val MAX_FILE_NAME_BYTES = 240

/** Strips anything that could escape the target directory or hide the file, and caps the name's length in bytes. */
fun sanitizeFileName(name: String?): String {
    val base = name.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .filter { it >= ' ' && it != '\u007f' }.trim().trimStart('.')
    if (base.isBlank()) return "file"
    return fitBytes(base, MAX_FILE_NAME_BYTES)
}

/** Shortens [name] to at most [max] UTF-8 bytes: cuts whole characters off the end of the stem and keeps a short extension. */
private fun fitBytes(name: String, max: Int): String {
    if (name.encodeToByteArray().size <= max) return name
    val dot = name.lastIndexOf('.')
    var ext = ""
    if (dot > 0 && name.length - dot <= 16) ext = name.substring(dot)
    var stem = name.substring(0, name.length - ext.length)
    // Every character is at least one byte, so more than [max] characters never fit
    if (stem.length > max) stem = stem.substring(0, max)
    if (stem.isNotEmpty() && stem.last().isHighSurrogate()) stem = stem.substring(0, stem.length - 1)
    while (stem.isNotEmpty() && (stem + ext).encodeToByteArray().size > max) {
        var cut = stem.length - 1
        if (cut > 0 && stem[cut].isLowSurrogate() && stem[cut - 1].isHighSurrogate()) cut -= 1
        stem = stem.substring(0, cut)
    }
    stem = stem.trimEnd()
    if (stem.isEmpty()) stem = "file"
    return stem + ext
}
