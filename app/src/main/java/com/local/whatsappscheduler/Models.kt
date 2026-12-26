package com.local.whatsappscheduler

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ScheduleItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val phone: String, // digits only with country code
    val message: String,
    val hour: Int,     // 0..23
    val minute: Int,   // 0..59
    val days: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7), // Calendar.SUNDAY=1 .. Calendar.SATURDAY=7
    val enabled: Boolean = true,
    val repeatMode: String = MODE_DAILY, // "once" | "daily" | "weekdays" | "custom"
    val onceDate: String? = null,        // "yyyy-MM-dd" when repeatMode == "once"
    val completed: Boolean = false       // true after a one-time message is sent
) {
    companion object {
        const val MODE_ONCE = "once"
        const val MODE_DAILY = "daily"
        const val MODE_WEEKDAYS = "weekdays"
        const val MODE_WEEKENDS = "weekends"
        const val MODE_CUSTOM = "custom"

        val WEEKDAYS = setOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY
        )
        val WEEKENDS = setOf(Calendar.SATURDAY, Calendar.SUNDAY)
        val ALL_DAYS = setOf(1, 2, 3, 4, 5, 6, 7)

        fun formatTime12h(hour: Int, minute: Int): String {
            val h12 = when {
                hour == 0 -> 12
                hour > 12 -> hour - 12
                else -> hour
            }
            val amPm = if (hour >= 12) "PM" else "AM"
            return String.format(Locale.US, "%02d:%02d %s", h12, minute, amPm)
        }

        fun formatPrettyDate(ymd: String?): String {
            if (ymd.isNullOrBlank()) return "Pick date"
            return try {
                val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(ymd) ?: return ymd
                SimpleDateFormat("EEE, dd MMM yyyy", Locale.ENGLISH).format(parsed)
            } catch (_: Exception) {
                ymd
            }
        }

        fun formatShortDate(ymd: String?): String {
            if (ymd.isNullOrBlank()) return ""
            return try {
                val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(ymd) ?: return ymd
                SimpleDateFormat("dd MMM", Locale.ENGLISH).format(parsed)
            } catch (_: Exception) {
                ymd
            }
        }
    }

    fun isOneTime(): Boolean = repeatMode == MODE_ONCE

    fun isGroup(): Boolean = phone.contains("@g.us")

    fun displayRecipient(): String = if (isGroup()) "WhatsApp Group" else "+$phone"

    fun formattedTime(): String = formatTime12h(hour, minute)

    fun formattedDays(): String {
        if (isOneTime()) {
            return if (!onceDate.isNullOrBlank()) "Once · ${formatShortDate(onceDate)}" else "Once"
        }
        return when {
            days.size == 7 -> "Every day"
            days == WEEKDAYS -> "Weekdays"
            days == WEEKENDS -> "Weekends"
            else -> listOf(
                Calendar.SUNDAY to "Sun",
                Calendar.MONDAY to "Mon",
                Calendar.TUESDAY to "Tue",
                Calendar.WEDNESDAY to "Wed",
                Calendar.THURSDAY to "Thu",
                Calendar.FRIDAY to "Fri",
                Calendar.SATURDAY to "Sat"
            ).filter { days.contains(it.first) }.joinToString(", ") { it.second }
        }
    }

    fun nextTriggerMillis(nowMillis: Long = System.currentTimeMillis()): Long? {
        if (!enabled || completed) return null

        if (isOneTime()) {
            val dateStr = onceDate ?: return null
            val parts = dateStr.split("-")
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            val cal = Calendar.getInstance().apply {
                set(Calendar.YEAR, y)
                set(Calendar.MONTH, m - 1)
                set(Calendar.DAY_OF_MONTH, d)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return if (cal.timeInMillis > nowMillis + 1000L) cal.timeInMillis else null
        }

        if (days.isEmpty()) return null
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMillis
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        for (offset in 0..7) {
            val candidate = cal.clone() as Calendar
            candidate.add(Calendar.DAY_OF_YEAR, offset)
            val dow = candidate.get(Calendar.DAY_OF_WEEK)
            if (days.contains(dow) && candidate.timeInMillis > nowMillis + 1000L) {
                return candidate.timeInMillis
            }
        }
        return null
    }

    fun formattedNextRun(nowMillis: Long = System.currentTimeMillis()): String {
        if (completed) return "Sent"
        if (!enabled) return "Paused"
        val next = nextTriggerMillis(nowMillis) ?: return "Date passed"
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val nextCal = Calendar.getInstance().apply { timeInMillis = next }
        val sameDay = nowCal.get(Calendar.YEAR) == nextCal.get(Calendar.YEAR) &&
            nowCal.get(Calendar.DAY_OF_YEAR) == nextCal.get(Calendar.DAY_OF_YEAR)
        val tomCal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, 1)
        }
        val tomorrow = tomCal.get(Calendar.YEAR) == nextCal.get(Calendar.YEAR) &&
            tomCal.get(Calendar.DAY_OF_YEAR) == nextCal.get(Calendar.DAY_OF_YEAR)

        return when {
            sameDay -> "Today, ${formattedTime()}"
            tomorrow -> "Tomorrow, ${formattedTime()}"
            else -> SimpleDateFormat("EEE dd MMM, hh:mm a", Locale.ENGLISH).format(Date(next))
        }
    }
}

data class LogEntry(
    val timestamp: Long = System.currentTimeMillis(),
    val status: String, // "success" | "error" | "info"
    val label: String,
    val phone: String,
    val detail: String
)

object MessageRenderer {
    fun todayKey(now: Date = Date()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)

    fun render(template: String, now: Date = Date()): String {
        val dateStr = SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH).format(now)
        val dayStr = SimpleDateFormat("EEEE", Locale.ENGLISH).format(now)
        val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(now)
        val isoStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        return template
            .replace("{{date}}", dateStr)
            .replace("{{day}}", dayStr)
            .replace("{{time}}", timeStr)
            .replace("{{iso_date}}", isoStr)
    }

    fun digitsOnly(raw: String): String = raw.filter { it.isDigit() }
}
