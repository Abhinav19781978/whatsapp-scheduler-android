package com.local.whatsappscheduler

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ScheduleStore(context: Context) {
    private val prefs = context.getSharedPreferences("wa_scheduler_prefs", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "schedules.json")
    private val sentFile = File(context.filesDir, "sent_log.json")
    private val logFile = File(context.filesDir, "activity_log.json")
    private val groupsCacheFile = File(context.filesDir, "groups_cache.json")

    companion object {
        private const val MAX_LOGS = 100
        private val lock = Any()
    }

    fun hasAcceptedNotice(): Boolean = prefs.getBoolean("accepted_notice", false)

    fun setAcceptedNotice(accepted: Boolean) {
        prefs.edit().putBoolean("accepted_notice", accepted).apply()
    }

    fun listSchedules(): List<ScheduleItem> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val daysArr = obj.optJSONArray("days")
                val days = mutableSetOf<Int>()
                if (daysArr != null) {
                    for (j in 0 until daysArr.length()) days.add(daysArr.getInt(j))
                }
                if (days.isEmpty()) days.addAll(1..7)
                val inferredMode = when {
                    days.size == 7 -> ScheduleItem.MODE_DAILY
                    days == ScheduleItem.WEEKDAYS -> ScheduleItem.MODE_WEEKDAYS
                    days == ScheduleItem.WEEKENDS -> ScheduleItem.MODE_WEEKENDS
                    else -> ScheduleItem.MODE_CUSTOM
                }
                val onceDateRaw = obj.optString("onceDate", "").takeIf { it.isNotBlank() }
                ScheduleItem(
                    id = obj.getString("id"),
                    label = obj.optString("label", obj.getString("phone")),
                    phone = obj.getString("phone"),
                    message = obj.getString("message"),
                    hour = obj.getInt("hour"),
                    minute = obj.getInt("minute"),
                    days = days,
                    enabled = obj.optBoolean("enabled", true),
                    repeatMode = obj.optString("repeatMode", inferredMode).ifBlank { inferredMode },
                    onceDate = onceDateRaw,
                    completed = obj.optBoolean("completed", false)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getSchedule(id: String): ScheduleItem? = listSchedules().firstOrNull { it.id == id }

    fun saveSchedule(item: ScheduleItem) = synchronized(lock) {
        val current = listSchedules().toMutableList()
        val idx = current.indexOfFirst { it.id == item.id }
        if (idx >= 0) current[idx] = item else current.add(0, item)
        writeSchedules(current)
    }

    fun deleteSchedule(id: String) = synchronized(lock) {
        val updated = listSchedules().filterNot { it.id == id }
        writeSchedules(updated)
    }

    private fun writeSchedules(items: List<ScheduleItem>) {
        val arr = JSONArray()
        items.forEach { s ->
            val daysArr = JSONArray()
            s.days.sorted().forEach { daysArr.put(it) }
            val obj = JSONObject()
                .put("id", s.id)
                .put("label", s.label)
                .put("phone", s.phone)
                .put("message", s.message)
                .put("hour", s.hour)
                .put("minute", s.minute)
                .put("days", daysArr)
                .put("enabled", s.enabled)
                .put("repeatMode", s.repeatMode)
                .put("completed", s.completed)
            if (!s.onceDate.isNullOrBlank()) {
                obj.put("onceDate", s.onceDate)
            }
            arr.put(obj)
        }
        file.writeText(arr.toString())
    }

    fun wasSentToday(scheduleId: String, todayKey: String): Boolean = synchronized(lock) {
        val obj = readSentMap()
        return obj.optString(scheduleId, "") == todayKey
    }

    fun markSentToday(scheduleId: String, todayKey: String) = synchronized(lock) {
        val obj = readSentMap()
        obj.put(scheduleId, todayKey)
        sentFile.writeText(obj.toString())
    }

    private fun readSentMap(): JSONObject {
        if (!sentFile.exists()) return JSONObject()
        return try {
            JSONObject(sentFile.readText())
        } catch (_: Exception) {
            JSONObject()
        }
    }

    fun addLog(entry: LogEntry) = synchronized(lock) {
        val current = listLogs().toMutableList()
        current.add(0, entry)
        val trimmed = current.take(MAX_LOGS)
        val arr = JSONArray()
        trimmed.forEach {
            arr.put(
                JSONObject()
                    .put("timestamp", it.timestamp)
                    .put("status", it.status)
                    .put("label", it.label)
                    .put("phone", it.phone)
                    .put("detail", it.detail)
            )
        }
        logFile.writeText(arr.toString())
    }

    fun listLogs(): List<LogEntry> = synchronized(lock) {
        if (!logFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(logFile.readText())
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                LogEntry(
                    timestamp = obj.optLong("timestamp", 0L),
                    status = obj.optString("status", "info"),
                    label = obj.optString("label", ""),
                    phone = obj.optString("phone", ""),
                    detail = obj.optString("detail", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearLogs() = synchronized(lock) {
        if (logFile.exists()) logFile.delete()
    }

    fun saveGroupsCache(json: String) = synchronized(lock) {
        groupsCacheFile.writeText(json)
    }

    fun loadGroupsCache(): String = synchronized(lock) {
        if (!groupsCacheFile.exists()) return "[]"
        return try {
            groupsCacheFile.readText().ifBlank { "[]" }
        } catch (_: Exception) {
            "[]"
        }
    }
}
