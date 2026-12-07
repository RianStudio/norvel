package app.rianstudio.norvel.core.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal data class ReminderMoment(val at: Long, val offset: ZoneOffset)

internal fun reminderMoments(date: LocalDate, time: LocalTime, zone: ZoneId): List<ReminderMoment> {
    val local = date.atTime(time)
    return zone.rules.getValidOffsets(local).map { ReminderMoment(local.toInstant(it).toEpochMilli(), it) }
}

internal fun reviewTime(at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val value = Instant.ofEpochMilli(at).atZone(zone)
    val text = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault()).format(value)
    val offset = if (value.offset == ZoneOffset.UTC) "+00:00" else value.offset.id
    return "$text (UTC$offset)"
}
