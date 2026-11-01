package dev.emili.landrop.ui

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "14:05" today, "3 Oct 14:05" otherwise. */
fun formatTime(epochMs: Long): String {
    val tz = TimeZone.currentSystemDefault()
    val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(tz)
    val today = Clock.System.now().toLocalDateTime(tz).date
    val hm = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
    return if (t.date == today) hm else "${t.day} ${MONTHS[t.month.ordinal]} $hm"
}

/** "14:05". */
fun formatClock(epochMs: Long): String {
    val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
}

/** Day group header: "Today", "Yesterday", "3 Oct" or "3 Oct 2025". */
fun dayLabel(epochMs: Long): String {
    val tz = TimeZone.currentSystemDefault()
    val d = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(tz).date
    val today = Clock.System.now().toLocalDateTime(tz).date
    return when (today.toEpochDays() - d.toEpochDays()) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> if (d.year == today.year) "${d.day} ${MONTHS[d.month.ordinal]}" else "${d.day} ${MONTHS[d.month.ordinal]} ${d.year}"
    }
}
