package com.local.whatsappscheduler

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import wabridge.Wabridge

/**
 * Low-battery "wake-up and send" Foreground Service:
 * - Works silently even when the phone screen is locked.
 * - Handles both recurring schedules and single-date one-time schedules.
 */
class SendForegroundService : Service() {
    companion object {
        const val EXTRA_SCHEDULE_ID = "schedule_id"
        const val EXTRA_IS_TEST = "is_test"
        const val ACTION_DATA_CHANGED = "com.local.whatsappscheduler.DATA_CHANGED"
        private const val CHANNEL_SENDING = "wa_sending"
        private const val CHANNEL_ALERTS = "wa_alerts"
        private const val FG_NOTIF_ID = 1001
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val scheduleId = intent?.getStringExtra(EXTRA_SCHEDULE_ID)
        val isTest = intent?.getBooleanExtra(EXTRA_IS_TEST, false) ?: false

        val fgNotification = NotificationCompat.Builder(this, CHANNEL_SENDING)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("WhatsApp Scheduler")
            .setContentText("Sending scheduled message…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FG_NOTIF_ID, fgNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(FG_NOTIF_ID, fgNotification)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WhatsAppScheduler::SendWakeLock")
            .apply { acquire(90_000L) }

        scope.launch {
            try {
                handleSend(scheduleId, isTest)
            } finally {
                sendBroadcast(Intent(ACTION_DATA_CHANGED).setPackage(packageName))
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleSend(scheduleId: String?, isTest: Boolean) {
        if (scheduleId == null) return
        val store = ScheduleStore(this)
        val item = store.getSchedule(scheduleId) ?: return

        // Recurring schedules re-arm for their next occurrence; one-time schedules do NOT.
        if (!isTest && !item.isOneTime()) {
            AlarmScheduler.schedule(this, item)
        }

        if (!isTest && item.completed) {
            return
        }

        val todayKey = MessageRenderer.todayKey()
        if (!isTest && store.wasSentToday(item.id, todayKey)) {
            return
        }

        if (!isOnline()) {
            store.addLog(
                LogEntry(
                    status = "info",
                    label = item.label,
                    phone = item.displayRecipient(),
                    detail = "Offline — queued to retry automatically when internet returns."
                )
            )
            if (!isTest) RetryWorker.enqueueWhenOnline(this, item.id)
            return
        }

        val rendered = MessageRenderer.render(item.message)
        val dbDir = java.io.File(filesDir, "wa_session").absolutePath

        try {
            Wabridge.sendTextOnce(dbDir, item.phone, rendered, true)
            if (!isTest) {
                store.markSentToday(item.id, todayKey)
                if (item.isOneTime()) {
                    store.saveSchedule(item.copy(enabled = false, completed = true))
                    AlarmScheduler.cancel(this, item.id)
                }
            }
            store.addLog(
                LogEntry(
                    status = "success",
                    label = item.label,
                    phone = item.displayRecipient(),
                    detail = when {
                        isTest -> "Test sent: \"$rendered\""
                        item.isOneTime() -> "One-time message sent: \"$rendered\""
                        else -> "Sent: \"$rendered\""
                    }
                )
            )
            postAlert(
                id = (System.currentTimeMillis() and 0xFFFF).toInt(),
                title = if (isTest) "Test Sent" else "WhatsApp Message Sent",
                body = "To ${item.label}: \"${rendered.take(90)}\""
            )
        } catch (e: Exception) {
            val msg = e.message ?: "Unknown error"
            store.addLog(
                LogEntry(
                    status = "error",
                    label = item.label,
                    phone = item.displayRecipient(),
                    detail = msg
                )
            )
            postAlert(
                id = (System.currentTimeMillis() and 0xFFFF).toInt(),
                title = "Failed to send to ${item.label}",
                body = msg
            )
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SENDING,
                    "Scheduled Send Progress",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ALERTS,
                    "Message Status Alerts",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
    }

    private fun postAlert(id: Int, title: String, body: String) {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(id, n)
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }
}
