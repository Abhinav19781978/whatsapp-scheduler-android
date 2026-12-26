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
    val enabled: Boolean = true
) {
    fun formattedTime(): String {
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val amPm = if (hour >= 12) "PM" else "AM"
        return String.format(Locale.US, "%02d:%02d %s", h12, minute, amPm)
    }

    fun formattedDays(): String {
        val weekdays = setOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY
        )
        val weekends = setOf(Calendar.SATURDAY, Calendar.SUNDAY)
        return when {
            days.size == 7 -> "Every day"
            days == weekdays -> "Weekdays"
            days == weekends -> "Weekends"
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
        if (!enabled || days.isEmpty()) return null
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
