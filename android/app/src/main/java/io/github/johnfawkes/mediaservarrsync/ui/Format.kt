package io.github.johnfawkes.mediaservarrsync.ui

import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

object Format {
    // Built per call so a locale change while the app runs is picked up.
    private val time get() = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    private val dateTime get() = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())

    /** "just now", "12 min ago", "3 h ago", else a date. */
    fun relative(ts: String, now: OffsetDateTime = OffsetDateTime.now()): String {
        val t = parse(ts) ?: return ts
        val mins = Duration.between(t, now).toMinutes()
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "$mins min ago"
            mins < 24 * 60 -> "${mins / 60} h ago"
            else -> t.atZoneSameInstant(ZoneId.systemDefault()).format(dateTime)
        }
    }

    /** "Dec 9", or "Dec 9, 2027" outside the current year. */
    fun day(ts: String, now: OffsetDateTime = OffsetDateTime.now()): String {
        val t = parse(ts)?.atZoneSameInstant(ZoneId.systemDefault()) ?: return ts
        val pattern = if (t.year == now.year) "MMM d" else "MMM d, yyyy"
        return t.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    fun clock(ts: String): String =
        parse(ts)?.atZoneSameInstant(ZoneId.systemDefault())?.format(time) ?: ""

    private fun parse(ts: String): OffsetDateTime? = try {
        OffsetDateTime.parse(ts)
    } catch (_: DateTimeParseException) {
        null
    }

    /** Same as the web UI's fmtBytes: the server reports bandwidth as bytes per second. */
    fun bytesPerSecond(b: Long): String = when {
        b < 1024 -> "$b B/s"
        b < 1_048_576 -> String.format(Locale.US, "%.1f KB/s", b / 1024.0)
        b < 1_073_741_824 -> String.format(Locale.US, "%.1f MB/s", b / 1_048_576.0)
        else -> String.format(Locale.US, "%.2f GB/s", b / 1_073_741_824.0)
    }

    /** A file size: "2.1 MB". */
    fun bytes(b: Long): String = bytesPerSecond(b).removeSuffix("/s")

    fun duration(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }

    fun seconds(s: Double): String = if (s < 10) String.format(Locale.US, "%.1fs", s) else "${s.toLong()}s"
}
