package app.rianstudio.norvel.reminders

import java.time.Instant
import java.time.ZoneId

internal data class ReminderPolicy(
    val enabled: Boolean = false,
    val quietStart: Int = 22,
    val quietEnd: Int = 8,
    val gapMinutes: Int = 60,
) {
    init {
        require(quietStart in 0..23 && quietEnd in 0..23 && gapMinutes in 1..1440)
    }

    fun allowedAt(due: Long, now: Long, lastNotice: Long, zone: ZoneId): Long {
        val intervalEnd = if (lastNotice in 1..now) lastNotice + gapMinutes * 60_000L else now
        val earliest = maxOf(due, now, intervalEnd)
        val local = Instant.ofEpochMilli(earliest).atZone(zone)
        val hour = local.hour
        val quiet = if (quietStart <= quietEnd) hour in quietStart until quietEnd
            else hour >= quietStart || hour < quietEnd
        if (!quiet) return earliest
        val endDate = if (hour >= quietEnd) local.toLocalDate().plusDays(1) else local.toLocalDate()
        return endDate.atTime(quietEnd, 0).atZone(zone).toInstant().toEpochMilli()
    }
}
