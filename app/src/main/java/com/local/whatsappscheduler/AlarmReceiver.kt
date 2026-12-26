package com.local.whatsappscheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val scheduleId = intent.getStringExtra("schedule_id") ?: return
        val serviceIntent = Intent(context, SendForegroundService::class.java).apply {
            putExtra(SendForegroundService.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(SendForegroundService.EXTRA_IS_TEST, false)
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
