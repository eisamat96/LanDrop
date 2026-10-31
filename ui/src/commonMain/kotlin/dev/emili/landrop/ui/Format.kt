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
