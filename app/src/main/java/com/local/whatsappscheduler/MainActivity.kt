package com.local.whatsappscheduler

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.local.whatsappscheduler.databinding.ActivityMainBinding
import com.local.whatsappscheduler.databinding.DialogContactsBinding
import com.local.whatsappscheduler.databinding.DialogGroupsBinding
import com.local.whatsappscheduler.databinding.DialogLogsBinding
import com.local.whatsappscheduler.databinding.DialogScheduleBinding
import org.json.JSONArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import wabridge.PairCallback
import wabridge.Wabridge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: ScheduleStore
    private lateinit var adapter: ScheduleAdapter
    private lateinit var dbDir: String
    private var currentFilter: Int = FILTER_ALL

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_RECURRING = 1
        private const val FILTER_ONCE = 2
        private const val FILTER_SENT = 3
    }

    private val dataChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshSchedules()
        }
    }

    private var pendingContactsReload: (() -> Unit)? = null

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissionBanner()
        }

    private val contactsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                pendingContactsReload?.invoke()
            } else {
                Toast.makeText(
                    this,
                    "Contacts permission denied. You can still type numbers or tap Sync WA.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = ScheduleStore(this)
        dbDir = File(filesDir, "wa_session").absolutePath

        adapter = ScheduleAdapter(
            onToggle = { item, enabled ->
                if (enabled && (item.completed || (item.isOneTime() && item.nextTriggerMillis() == null))) {
                    Toast.makeText(this, "Pick a future date to schedule again", Toast.LENGTH_SHORT).show()
                    showScheduleSheet(item.copy(completed = false, enabled = true))
                    refreshSchedules()
                    return@ScheduleAdapter
                }
                val updated = item.copy(enabled = enabled, completed = if (enabled) false else item.completed)
                store.saveSchedule(updated)
                AlarmScheduler.schedule(this, updated)
                refreshSchedules()
            },
            onTest = { item -> sendTestNow(item) },
            onEdit = { item -> showScheduleSheet(item) },
            onDelete = { item ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Delete schedule?")
                    .setMessage("Remove \"${item.label}\" (${item.formattedDays()} at ${item.formattedTime()})?")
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

        binding.fabAdd.setOnClickListener { showScheduleSheet(null) }
        binding.btnEmptyAdd.setOnClickListener { showScheduleSheet(null) }
        binding.btnLink.setOnClickListener { startLinkFlow() }
        binding.btnUnlink.setOnClickListener { confirmUnlink() }
        binding.btnLogs.setOnClickListener { showLogsSheet() }
        binding.btnBattery.setOnClickListener { requestBatteryExemption() }
        binding.btnAlarms.setOnClickListener { requestExactAlarmPermission() }

        binding.filterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipFilterRecurring -> FILTER_RECURRING
                R.id.chipFilterOnce -> FILTER_ONCE
                R.id.chipFilterSent -> FILTER_SENT
                else -> FILTER_ALL
            }
            refreshSchedules()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        AlarmScheduler.rescheduleAll(this)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(SendForegroundService.ACTION_DATA_CHANGED)
        ContextCompat.registerReceiver(
            this,
            dataChangedReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(dataChangedReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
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
                    binding.cardConnection.setBackgroundResource(R.drawable.bg_card_hero_connected)
                    binding.dotStatus.setBackgroundResource(R.drawable.bg_dot_green)
                    binding.tvConnectionStatus.text = phone.ifEmpty { "WhatsApp Connected" }
                    binding.tvConnectionSub.text = "Ready to send silently — even when locked."
                    binding.btnLink.text = "Re-link"
                    binding.btnUnlink.visibility = View.VISIBLE
                } else {
                    binding.cardConnection.setBackgroundResource(R.drawable.bg_card_hero_disconnected)
                    binding.dotStatus.setBackgroundResource(R.drawable.bg_dot_amber)
                    binding.tvConnectionStatus.text = "WhatsApp Not Linked"
                    binding.tvConnectionSub.text = "Link once with an 8-digit pairing code to enable auto-sends."
                    binding.btnLink.text = "Link"
                    binding.btnUnlink.visibility = View.GONE
                }
            }
        }
    }

    private fun refreshSchedules() {
        val all = store.listSchedules()
        val now = System.currentTimeMillis()
        val activeItems = all.filter { it.enabled && !it.completed }
        val soonest = activeItems
            .mapNotNull { item -> item.nextTriggerMillis(now)?.let { item to it } }
            .minByOrNull { it.second }

        binding.tvStatActive.text = "${activeItems.size} active"
        binding.tvStatNext.text = soonest
            ?.let { "Next: ${it.first.label} · ${it.first.formattedNextRun(now)}" }
            ?: "Next: None scheduled"

        val filtered = when (currentFilter) {
            FILTER_RECURRING -> all.filter { !it.isOneTime() && !it.completed }
            FILTER_ONCE -> all.filter { it.isOneTime() && !it.completed }
            FILTER_SENT -> all.filter { it.completed }
            else -> all
        }.sortedWith(
            compareBy<ScheduleItem>(
                { it.completed },
                { !it.enabled },
                { it.nextTriggerMillis(now) ?: Long.MAX_VALUE }
            )
        )

        adapter.submit(filtered)
        binding.emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.rvSchedules.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE

        if (filtered.isEmpty()) {
            binding.tvEmptyTitle.text = when (currentFilter) {
                FILTER_RECURRING -> "No recurring schedules"
                FILTER_ONCE -> "No one-time messages"
                FILTER_SENT -> "No sent one-time messages yet"
                else -> "No scheduled messages"
            }
            binding.tvEmptySub.text = when (currentFilter) {
                FILTER_SENT -> "Completed single-date messages will show up here."
                else -> "Schedule a one-time message on a single date\nor repeat it automatically every day."
            }
            binding.btnEmptyAdd.visibility = if (currentFilter == FILTER_SENT) View.GONE else View.VISIBLE
        }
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
                    "• Your WhatsApp session stays ONLY on this phone.\n\n" +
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
            .setMessage("Enter your own WhatsApp number with country code:")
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
            .setTitle("Connecting…")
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

    private fun showScheduleSheet(existing: ScheduleItem?) {
        val sheet = BottomSheetDialog(this)
        val db = DialogScheduleBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(db.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        val ymdFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val defaultCal = Calendar.getInstance()
        val tomorrowDefault = ymdFmt.format(defaultCal.time)

        var isOnce = existing?.isOneTime() ?: false
        var pickedHour = existing?.hour ?: 9
        var pickedMinute = existing?.minute ?: 0
        var pickedDate: String = existing?.onceDate ?: tomorrowDefault
        val selectedDays = (existing?.days ?: ScheduleItem.ALL_DAYS).toMutableSet()

        val dayButtons: List<Pair<Int, MaterialButton>> = listOf(
            Calendar.SUNDAY to db.btnDaySun,
            Calendar.MONDAY to db.btnDayMon,
            Calendar.TUESDAY to db.btnDayTue,
            Calendar.WEDNESDAY to db.btnDayWed,
            Calendar.THURSDAY to db.btnDayThu,
            Calendar.FRIDAY to db.btnDayFri,
            Calendar.SATURDAY to db.btnDaySat
        )

        fun renderDayButtons() {
            val activeBg = ContextCompat.getColor(this, R.color.accent_green_soft)
            val activeText = ContextCompat.getColor(this, R.color.accent_green_text)
            val activeStroke = ContextCompat.getColor(this, R.color.accent_green)
            val idleText = ContextCompat.getColor(this, R.color.text_secondary)
            val idleStroke = ContextCompat.getColor(this, R.color.card_stroke)

            dayButtons.forEach { (dayConst, btn) ->
                val active = selectedDays.contains(dayConst)
                btn.backgroundTintList = ColorStateList.valueOf(
                    if (active) activeBg else android.graphics.Color.TRANSPARENT
                )
                btn.setTextColor(if (active) activeText else idleText)
                btn.strokeColor = ColorStateList.valueOf(if (active) activeStroke else idleStroke)
            }
        }

        fun renderModeUI() {
            db.boxPickDate.visibility = if (isOnce) View.VISIBLE else View.GONE
            db.sectionRepeatDays.visibility = if (isOnce) View.GONE else View.VISIBLE
            db.tvPickedDate.text = ScheduleItem.formatPrettyDate(pickedDate)
            db.tvPickedTime.text = ScheduleItem.formatTime12h(pickedHour, pickedMinute)
            renderDayButtons()
        }

        db.tvSheetTitle.text = if (existing == null) "New Schedule" else "Edit Schedule"
        if (existing != null) {
            db.etPhone.setText(if (existing.isGroup()) existing.phone else "+${existing.phone}")
            db.etLabel.setText(existing.label)
            db.etMessage.setText(existing.message)
        }

        db.btnPickContact.setOnClickListener {
            showContactPickerSheet { picked ->
                db.etPhone.setText("+${picked.phone}")
                db.etPhone.error = null
                if (db.etLabel.text.toString().trim().isEmpty() ||
                    MessageRenderer.digitsOnly(db.etLabel.text.toString()) == picked.phone
                ) {
                    db.etLabel.setText(picked.name)
                }
            }
        }

        db.btnPickGroup.setOnClickListener {
            showGroupPickerSheet { picked ->
                db.etPhone.setText(picked.jid)
                db.etPhone.error = null
                db.etLabel.setText(picked.name)
            }
        }

        db.toggleMode.check(if (isOnce) R.id.btnModeOnce else R.id.btnModeRepeat)
        db.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            isOnce = checkedId == R.id.btnModeOnce
            renderModeUI()
        }

        db.boxPickDate.setOnClickListener {
            val cal = Calendar.getInstance()
            val parts = pickedDate.split("-")
            if (parts.size == 3) {
                parts[0].toIntOrNull()?.let { cal.set(Calendar.YEAR, it) }
                parts[1].toIntOrNull()?.let { cal.set(Calendar.MONTH, it - 1) }
                parts[2].toIntOrNull()?.let { cal.set(Calendar.DAY_OF_MONTH, it) }
            }
            val dlg = DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    pickedDate = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth)
                    db.tvPickedDate.text = ScheduleItem.formatPrettyDate(pickedDate)
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            )
            dlg.datePicker.minDate = System.currentTimeMillis() - 60_000L
            dlg.show()
        }

        db.boxPickTime.setOnClickListener {
            TimePickerDialog(
                this,
                { _, hourOfDay, minute ->
                    pickedHour = hourOfDay
                    pickedMinute = minute
                    db.tvPickedTime.text = ScheduleItem.formatTime12h(pickedHour, pickedMinute)
                },
                pickedHour,
                pickedMinute,
                false
            ).show()
        }

        dayButtons.forEach { (dayConst, btn) ->
            btn.setOnClickListener {
                if (selectedDays.contains(dayConst) && selectedDays.size > 1) {
                    selectedDays.remove(dayConst)
                } else {
                    selectedDays.add(dayConst)
                }
                renderDayButtons()
            }
        }

        db.chipPresetDaily.setOnClickListener {
            selectedDays.clear()
            selectedDays.addAll(ScheduleItem.ALL_DAYS)
            renderDayButtons()
        }
        db.chipPresetWeekdays.setOnClickListener {
            selectedDays.clear()
            selectedDays.addAll(ScheduleItem.WEEKDAYS)
            renderDayButtons()
        }
        db.chipPresetWeekends.setOnClickListener {
            selectedDays.clear()
            selectedDays.addAll(ScheduleItem.WEEKENDS)
            renderDayButtons()
        }

        fun insertToken(token: String) {
            val editable = db.etMessage.text ?: return
            val start = db.etMessage.selectionStart.coerceAtLeast(0)
            val end = db.etMessage.selectionEnd.coerceAtLeast(start)
            editable.replace(start, end, token)
            db.etMessage.requestFocus()
        }

        db.chipTokenDate.setOnClickListener { insertToken("{{date}}") }
        db.chipTokenDay.setOnClickListener { insertToken("{{day}}") }
        db.chipTokenTime.setOnClickListener { insertToken("{{time}}") }
        db.chipTokenIso.setOnClickListener { insertToken("{{iso_date}}") }

        db.btnSheetCancel.setOnClickListener { sheet.dismiss() }

        db.btnSheetSave.setOnClickListener {
            val rawTarget = db.etPhone.text.toString().trim()
            val isGroupJid = rawTarget.contains("@g.us")
            val storedTarget = if (isGroupJid) rawTarget else MessageRenderer.digitsOnly(rawTarget)
            val msg = db.etMessage.text.toString().trim()
            if (!isGroupJid && (storedTarget.length < 7 || storedTarget.length > 15)) {
                db.etPhone.error = "Include country code (7–15 digits) or pick a group"
                return@setOnClickListener
            }
            if (isGroupJid && storedTarget.substringBefore("@").isBlank()) {
                db.etPhone.error = "Invalid group ID"
                return@setOnClickListener
            }
            if (msg.isEmpty()) {
                db.etMessage.error = "Write a message"
                return@setOnClickListener
            }

            val defaultLabel = if (isGroupJid) "WhatsApp Group" else "+$storedTarget"
            val label = db.etLabel.text.toString().trim().ifEmpty { defaultLabel }
            val mode = when {
                isOnce -> ScheduleItem.MODE_ONCE
                selectedDays == ScheduleItem.ALL_DAYS -> ScheduleItem.MODE_DAILY
                selectedDays == ScheduleItem.WEEKDAYS -> ScheduleItem.MODE_WEEKDAYS
                selectedDays == ScheduleItem.WEEKENDS -> ScheduleItem.MODE_WEEKENDS
                else -> ScheduleItem.MODE_CUSTOM
            }

            val item = (existing ?: ScheduleItem(
                label = label,
                phone = storedTarget,
                message = msg,
                hour = pickedHour,
                minute = pickedMinute
            )).copy(
                label = label,
                phone = storedTarget,
                message = msg,
                hour = pickedHour,
                minute = pickedMinute,
                days = if (isOnce) ScheduleItem.ALL_DAYS else selectedDays.toSet(),
                repeatMode = mode,
                onceDate = if (isOnce) pickedDate else null,
                enabled = true,
                completed = false
            )

            if (isOnce && item.nextTriggerMillis() == null) {
                Toast.makeText(this, "Choose a date & time in the future", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            store.saveSchedule(item)
            AlarmScheduler.schedule(this, item)
            refreshSchedules()
            sheet.dismiss()
            Toast.makeText(
                this,
                if (isOnce) "Scheduled once for ${item.formattedNextRun()}"
                else "Scheduled ${item.formattedDays()} at ${item.formattedTime()}",
                Toast.LENGTH_SHORT
            ).show()
        }

        renderModeUI()
        sheet.show()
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
                Toast.makeText(this@MainActivity, "Sending now…", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showLogsSheet() {
        val sheet = BottomSheetDialog(this)
        val db = DialogLogsBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(db.root)

        val logAdapter = LogAdapter(store.listLogs())
        db.rvLogs.layoutManager = LinearLayoutManager(this)
        db.rvLogs.adapter = logAdapter

        fun syncEmpty() {
            val empty = logAdapter.itemCount == 0
            db.tvLogsEmpty.visibility = if (empty) View.VISIBLE else View.GONE
            db.rvLogs.visibility = if (empty) View.GONE else View.VISIBLE
        }
        syncEmpty()

        db.btnClearLogs.setOnClickListener {
            store.clearLogs()
            logAdapter.submit(emptyList())
            syncEmpty()
        }

        sheet.show()
    }

    private fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    private fun showContactPickerSheet(onPicked: (ContactItem) -> Unit) {
        val sheet = BottomSheetDialog(this)
        val db = DialogContactsBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(db.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        var allContacts: List<ContactItem> = emptyList()
        var onlyWhatsApp = true
        var query = ""

        val contactAdapter = ContactAdapter { item ->
            onPicked(item)
            sheet.dismiss()
        }
        db.rvContacts.layoutManager = LinearLayoutManager(this)
        db.rvContacts.adapter = contactAdapter

        fun applyFilter() {
            val q = query.trim().lowercase(Locale.ROOT)
            val qDigits = MessageRenderer.digitsOnly(q)
            val filtered = allContacts.filter { c ->
                val matchesTab = !onlyWhatsApp || c.isWhatsApp
                if (!matchesTab) return@filter false
                if (q.isEmpty()) return@filter true
                c.name.lowercase(Locale.ROOT).contains(q) ||
                    (qDigits.isNotEmpty() && c.phone.contains(qDigits))
            }
            contactAdapter.submit(filtered)
            val empty = filtered.isEmpty()
            db.tvContactsEmpty.visibility = if (empty) View.VISIBLE else View.GONE
            db.rvContacts.visibility = if (empty) View.GONE else View.VISIBLE
            db.tvContactsStatus.text = if (onlyWhatsApp) {
                "${filtered.size} WhatsApp contact(s)"
            } else {
                "${filtered.size} contact(s)"
            }
        }

        fun loadContacts() {
            db.cardContactsPermission.visibility =
                if (hasContactsPermission()) View.GONE else View.VISIBLE
            db.tvContactsStatus.text = "Loading contacts…"

            CoroutineScope(Dispatchers.IO).launch {
                val loaded = loadMergedContacts()
                withContext(Dispatchers.Main) {
                    allContacts = loaded
                    // If user has no confirmed WA contacts yet but has phone contacts, show All tab cleanly
                    val waCount = loaded.count { it.isWhatsApp }
                    if (waCount == 0 && loaded.isNotEmpty() && onlyWhatsApp) {
                        onlyWhatsApp = false
                        db.contactFilterGroup.check(R.id.chipContactsAll)
                    }
                    applyFilter()
                }
            }
        }

        pendingContactsReload = { loadContacts() }
        sheet.setOnDismissListener { pendingContactsReload = null }

        db.btnGrantContacts.setOnClickListener {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }

        db.btnSyncWaContacts.setOnClickListener {
            db.btnSyncWaContacts.isEnabled = false
            db.btnSyncWaContacts.text = "Syncing…"
            db.tvContactsStatus.text = "Syncing WhatsApp contacts…"
            CoroutineScope(Dispatchers.IO).launch {
                val errorMsg = try {
                    Wabridge.syncContacts(dbDir)
                    null
                } catch (e: Exception) {
                    e.message ?: "Sync failed"
                }
                val loaded = loadMergedContacts()
                withContext(Dispatchers.Main) {
                    db.btnSyncWaContacts.isEnabled = true
                    db.btnSyncWaContacts.text = "Sync WA"
                    allContacts = loaded
                    if (errorMsg != null) {
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "Synced ${loaded.count { it.isWhatsApp }} WhatsApp contact(s)",
                            Toast.LENGTH_SHORT
                        ).show()
                        onlyWhatsApp = true
                        db.contactFilterGroup.check(R.id.chipContactsWa)
                    }
                    applyFilter()
                }
            }
        }

        db.contactFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            onlyWhatsApp = checkedIds.firstOrNull() == R.id.chipContactsWa
            applyFilter()
        }

        db.etSearchContact.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                applyFilter()
            }
        })

        // Ask once automatically on first open if not yet granted
        if (!hasContactsPermission()) {
            db.cardContactsPermission.visibility = View.VISIBLE
        }
        loadContacts()
        sheet.show()
    }

    private fun loadMergedContacts(): List<ContactItem> {
        val byKey = LinkedHashMap<String, ContactItem>()

        fun keyFor(digits: String): String =
            if (digits.length > 10) digits.takeLast(10) else digits

        fun upsert(name: String, rawPhone: String, isWhatsApp: Boolean) {
            val digits = MessageRenderer.digitsOnly(rawPhone)
            if (digits.length < 7 || digits.length > 15) return
            val cleanName = name.trim().ifEmpty { "+$digits" }
            val k = keyFor(digits)
            val prev = byKey[k]
            if (prev == null) {
                byKey[k] = ContactItem(name = cleanName, phone = digits, isWhatsApp = isWhatsApp)
            } else {
                // Prefer full international digits and saved non-numeric display name
                val betterPhone = if (digits.length >= prev.phone.length) digits else prev.phone
                val prevIsNum = prev.name.startsWith("+")
                val newIsNum = cleanName.startsWith("+")
                val betterName = when {
                    prevIsNum && !newIsNum -> cleanName
                    else -> prev.name
                }
                byKey[k] = ContactItem(
                    name = betterName,
                    phone = betterPhone,
                    isWhatsApp = prev.isWhatsApp || isWhatsApp
                )
            }
        }

        // 1. Cached whatsmeow synced WhatsApp contacts (exact international JIDs)
        try {
            val json = Wabridge.getContactsJson(dbDir)
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                upsert(obj.optString("name"), obj.optString("phone"), true)
            }
        } catch (_: Exception) {
        }

        if (hasContactsPermission()) {
            // 2. Android ContactsProvider WhatsApp profile entries (fast, offline, real saved names)
            try {
                val selection = "${ContactsContract.Data.MIMETYPE}=? OR ${ContactsContract.Data.MIMETYPE}=?"
                val selectionArgs = arrayOf(
                    "vnd.android.cursor.item/vnd.com.whatsapp.profile",
                    "vnd.android.cursor.item/vnd.com.whatsapp.w4b.profile"
                )
                val projection = arrayOf(
                    ContactsContract.Data.DISPLAY_NAME,
                    ContactsContract.Data.DATA1
                )
                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME)
                    val dataIdx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                    while (cursor.moveToNext()) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val jid = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                        val num = jid.substringBefore("@")
                        upsert(name, num, true)
                    }
                }
            } catch (_: Exception) {
            }

            // 3. All Android phone contacts (shown under "All Contacts" tab)
            try {
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                )
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection,
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    while (cursor.moveToNext()) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                        upsert(name, num, false)
                    }
                }
            } catch (_: Exception) {
            }
        }

        return byKey.values.sortedWith(
            compareByDescending<ContactItem> { it.isWhatsApp }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun parseGroupsJson(json: String): List<GroupItem> {
        val list = mutableListOf<GroupItem>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val jid = obj.optString("jid")
                if (jid.isBlank()) continue
                list.add(
                    GroupItem(
                        jid = jid,
                        name = obj.optString("name", "Unnamed Group"),
                        members = obj.optInt("members", 0)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun showGroupPickerSheet(onPicked: (GroupItem) -> Unit) {
        val sheet = BottomSheetDialog(this)
        val db = DialogGroupsBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(db.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        var allGroups: List<GroupItem> = parseGroupsJson(store.loadGroupsCache())
        var query = ""

        val groupAdapter = GroupAdapter { item ->
            onPicked(item)
            sheet.dismiss()
        }
        db.rvGroups.layoutManager = LinearLayoutManager(this)
        db.rvGroups.adapter = groupAdapter

        fun applyFilter() {
            val q = query.trim().lowercase(Locale.ROOT)
            val filtered = allGroups.filter { g ->
                q.isEmpty() || g.name.lowercase(Locale.ROOT).contains(q)
            }
            groupAdapter.submit(filtered)
            val empty = filtered.isEmpty()
            db.tvGroupsEmpty.visibility = if (empty) View.VISIBLE else View.GONE
            db.rvGroups.visibility = if (empty) View.GONE else View.VISIBLE
            db.tvGroupsStatus.text = "${filtered.size} group(s)"
        }

        fun fetchGroupsLive() {
            db.btnRefreshGroups.isEnabled = false
            db.btnRefreshGroups.text = "Loading…"
            db.tvGroupsStatus.text = "Fetching joined groups from WhatsApp…"
            CoroutineScope(Dispatchers.IO).launch {
                val result = try {
                    val json = Wabridge.getJoinedGroupsJson(dbDir)
                    store.saveGroupsCache(json)
                    Result.success(parseGroupsJson(json))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                withContext(Dispatchers.Main) {
                    db.btnRefreshGroups.isEnabled = true
                    db.btnRefreshGroups.text = "Refresh"
                    result.onSuccess { list ->
                        allGroups = list
                        applyFilter()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            err.message ?: "Failed to load groups",
                            Toast.LENGTH_LONG
                        ).show()
                        applyFilter()
                    }
                }
            }
        }

        db.btnRefreshGroups.setOnClickListener { fetchGroupsLive() }

        db.etSearchGroup.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                applyFilter()
            }
        })

        applyFilter()
        if (allGroups.isEmpty()) {
            fetchGroupsLive()
        }
        sheet.show()
    }
}
