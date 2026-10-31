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

/** Strips anything that could escape the target directory or hide the file. */
fun sanitizeFileName(name: String?): String {
    val base = name.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .filter { it >= ' ' && it != '\u007f' }.trim().trimStart('.')
    return base.take(200).ifBlank { "file" }
}
