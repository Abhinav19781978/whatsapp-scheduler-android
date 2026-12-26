package com.local.whatsappscheduler

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.local.whatsappscheduler.databinding.ActivityMainBinding
import com.local.whatsappscheduler.databinding.DialogScheduleBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import wabridge.PairCallback
import wabridge.Wabridge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: ScheduleStore
    private lateinit var adapter: ScheduleAdapter
    private lateinit var dbDir: String

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissionBanner()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = ScheduleStore(this)
        dbDir = File(filesDir, "wa_session").absolutePath

        adapter = ScheduleAdapter(
            onToggle = { item, enabled ->
                val updated = item.copy(enabled = enabled)
                store.saveSchedule(updated)
                AlarmScheduler.schedule(this, updated)
                refreshSchedules()
            },
            onTest = { item -> sendTestNow(item) },
            onEdit = { item -> showScheduleDialog(item) },
            onDelete = { item ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Delete schedule?")
                    .setMessage("Remove daily message to ${item.label}?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        AlarmScheduler.cancel(this, item.id)
                        store.deleteSchedule(item.id)
                        refreshSchedules()
                    }
                    .show()
            }
        )

        binding.rvSchedules.layoutManager = LinearLayoutManager(this)
        binding.rvSchedules.adapter = adapter

        binding.fabAdd.setOnClickListener { showScheduleDialog(null) }
        binding.btnLink.setOnClickListener { startLinkFlow() }
        binding.btnUnlink.setOnClickListener { confirmUnlink() }
        binding.btnLogs.setOnClickListener { showLogsDialog() }
        binding.btnBattery.setOnClickListener { requestBatteryExemption() }
        binding.btnAlarms.setOnClickListener { requestExactAlarmPermission() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        AlarmScheduler.rescheduleAll(this)
    }

    override fun onResume() {
        super.onResume()
        refreshConnection()
        refreshSchedules()
        refreshPermissionBanner()
    }

    private fun refreshConnection() {
        CoroutineScope(Dispatchers.IO).launch {
            val linked = Wabridge.isLinked(dbDir)
            val phone = if (linked) Wabridge.getLinkedPhone(dbDir) else ""
            withContext(Dispatchers.Main) {
                if (linked) {
                    binding.tvConnectionStatus.text = "Connected: ${phone.ifEmpty { "WhatsApp" }}"
                    binding.tvConnectionSub.text = "Ready to send silently even when locked."
                    binding.btnLink.text = "Re-link"
                    binding.btnUnlink.visibility = View.VISIBLE
                } else {
                    binding.tvConnectionStatus.text = "WhatsApp: Not linked"
                    binding.tvConnectionSub.text = "Link once with an 8-digit pairing code."
                    binding.btnLink.text = "Link WhatsApp"
                    binding.btnUnlink.visibility = View.GONE
                }
            }
        }
    }

    private fun refreshSchedules() {
        val list = store.listSchedules()
        adapter.submit(list)
        binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshPermissionBanner() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val alarmOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        } else true

        binding.cardPermissions.visibility = if (batteryOk && alarmOk) View.GONE else View.VISIBLE
        binding.btnBattery.visibility = if (batteryOk) View.GONE else View.VISIBLE
        binding.btnAlarms.visibility = if (alarmOk) View.GONE else View.VISIBLE
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:$packageName")
                })
            } catch (_: Exception) {
                Toast.makeText(this, "Open Settings → Alarms & reminders", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startLinkFlow() {
        if (!store.hasAcceptedNotice()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Before you link")
                .setMessage(
                    "• Your WhatsApp session is stored ONLY on this phone.\n\n" +
                    "• Uses the unofficial WhatsApp Web linked-device protocol (whatsmeow). " +
                    "Keep messages personal and low-volume to avoid account restrictions."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("I Understand") { _, _ ->
                    store.setAcceptedNotice(true)
                    promptPhoneForPairing()
                }
                .show()
        } else {
            promptPhoneForPairing()
        }
    }

    private fun promptPhoneForPairing() {
        val input = EditText(this).apply {
            hint = "+91 98765 43210"
            inputType = InputType.TYPE_CLASS_PHONE
            setPadding(48, 32, 48, 24)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Link with 8-Digit Code")
            .setMessage("Enter your own WhatsApp phone number with country code:")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Get Code") { _, _ ->
                val rawPhone = input.text.toString().trim()
                if (MessageRenderer.digitsOnly(rawPhone).length < 7) {
                    Toast.makeText(this, "Enter a valid number with country code", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                beginPairing(rawPhone)
            }
            .show()
    }

    private fun beginPairing(rawPhone: String) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Connecting to WhatsApp…")
            .setMessage("Requesting your 8-digit pairing code…")
            .setCancelable(true)
            .setNegativeButton("Cancel") { _, _ ->
                CoroutineScope(Dispatchers.IO).launch { Wabridge.cancelPairing() }
            }
            .show()

        Wabridge.startPhonePairing(dbDir, rawPhone, object : PairCallback {
            override fun onCode(code: String) {
                runOnUiThread {
                    val formatted = if (code.length == 8 && !code.contains("-")) {
                        "${code.substring(0, 4)}-${code.substring(4)}"
                    } else code

                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("WhatsApp Pairing Code", formatted))

                    dialog.setTitle("Code Copied: $formatted")
                    dialog.setMessage(
                        "1. Open WhatsApp on your phone\n" +
                        "2. Settings → Linked Devices → Link a Device\n" +
                        "3. Tap \"Link with phone number instead\"\n" +
                        "4. Paste: $formatted\n\n" +
                        "Waiting for confirmation…"
                    )
                }
            }

            override fun onConnected(phone: String) {
                runOnUiThread {
                    dialog.dismiss()
                    Toast.makeText(this@MainActivity, "WhatsApp linked ($phone)!", Toast.LENGTH_LONG).show()
                    refreshConnection()
                }
            }

            override fun onError(message: String) {
                runOnUiThread {
                    dialog.dismiss()
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Pairing Failed")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        })
    }

    private fun confirmUnlink() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Unlink WhatsApp?")
            .setMessage("This logs out the linked device and deletes the local session database.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unlink & Wipe") { _, _ ->
                CoroutineScope(Dispatchers.IO).launch {
                    Wabridge.unlinkAndWipe(dbDir)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Session wiped", Toast.LENGTH_SHORT).show()
                        refreshConnection()
                    }
                }
            }
            .show()
    }

    private fun showScheduleDialog(existing: ScheduleItem?) {
        val db = DialogScheduleBinding.inflate(LayoutInflater.from(this))
        val weekdays = setOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY
        )

        db.timePicker.setIs24HourView(false)
        if (existing != null) {
            db.etPhone.setText("+${existing.phone}")
            db.etLabel.setText(existing.label)
            db.etMessage.setText(existing.message)
            db.timePicker.hour = existing.hour
            db.timePicker.minute = existing.minute
            db.cbWeekdaysOnly.isChecked = existing.days == weekdays
        } else {
            db.timePicker.hour = 9
            db.timePicker.minute = 0
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "New Daily Schedule" else "Edit Schedule")
            .setView(db.root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val digits = MessageRenderer.digitsOnly(db.etPhone.text.toString())
                val msg = db.etMessage.text.toString().trim()
                if (digits.length < 7 || digits.length > 15) {
                    Toast.makeText(this, "Enter valid phone with country code", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (msg.isEmpty()) {
                    Toast.makeText(this, "Message cannot be empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val label = db.etLabel.text.toString().trim().ifEmpty { "+$digits" }
                val days = if (db.cbWeekdaysOnly.isChecked) weekdays else (1..7).toSet()

                val item = (existing ?: ScheduleItem(
                    label = label,
                    phone = digits,
                    message = msg,
                    hour = db.timePicker.hour,
                    minute = db.timePicker.minute,
                    days = days,
                    enabled = true
                )).copy(
                    label = label,
                    phone = digits,
                    message = msg,
                    hour = db.timePicker.hour,
                    minute = db.timePicker.minute,
                    days = days
                )

                store.saveSchedule(item)
                AlarmScheduler.schedule(this, item)
                refreshSchedules()
                Toast.makeText(this, "Scheduled for ${item.formattedTime()}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun sendTestNow(item: ScheduleItem) {
        CoroutineScope(Dispatchers.IO).launch {
            val linked = Wabridge.isLinked(dbDir)
            withContext(Dispatchers.Main) {
                if (!linked) {
                    Toast.makeText(this@MainActivity, "Link WhatsApp first", Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val intent = Intent(this@MainActivity, SendForegroundService::class.java).apply {
                    putExtra(SendForegroundService.EXTRA_SCHEDULE_ID, item.id)
                    putExtra(SendForegroundService.EXTRA_IS_TEST, true)
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
                Toast.makeText(this@MainActivity, "Sending test message…", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showLogsDialog() {
        val logs = store.listLogs()
        val fmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.US)
        val body = if (logs.isEmpty()) {
            "No activity yet."
        } else {
            logs.take(30).joinToString("\n\n") {
                "[${it.status.uppercase()}] ${it.label} (${fmt.format(Date(it.timestamp))})\n${it.detail}"
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Recent Activity")
            .setMessage(body)
            .setPositiveButton("Close", null)
            .show()
    }
}
