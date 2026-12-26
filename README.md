# WhatsApp Scheduler for Android (Option 2 — Silent While Locked)

A standalone Android `.apk` that sends daily scheduled WhatsApp messages **silently even while the phone screen is locked**, using an embedded **`whatsmeow`** Go bridge (pure-Go SQLite via `modernc.org/sqlite`) + **`AlarmManager`** wake-up-and-send foreground service.

No Node.js server, no laptop, and no permanent background socket needed.

> **Important Notice**
> Uses **`go.mau.fi/whatsmeow`** (unofficial WhatsApp Web linked-device protocol). Automated messaging from personal accounts can violate WhatsApp's Terms of Service and risk account restrictions. Keep volume low and personal.

---

## How It Works (Low-Battery Wake-Up & Send)

1. User links their WhatsApp once via an **8-digit pairing code** (auto-copied to clipboard).
2. `AlarmManager.setExactAndAllowWhileIdle()` wakes the phone on the exact minute — **even when locked in Doze mode**.
3. `SendForegroundService` grabs a short 90-second `WakeLock`, connects `whatsmeow`, sends the message, persists Signal keys, disconnects cleanly, and stops itself.
4. If the phone is **offline** at send time, `WorkManager` retries automatically when internet returns.
5. `BootReceiver` re-arms all daily alarms automatically after reboot or timezone change.

---

## How to Build the `.apk` (Zero Local Installs via GitHub Actions)

Because compiling an Android `.apk` requires **JDK 17 + Android SDK/NDK + Go + `gomobile`**, the easiest way is pushing this folder to GitHub — the included workflow [build-apk.yml](.github/workflows/build-apk.yml) builds everything automatically on a free Ubuntu runner:

```bash
cd /Users/abhinavpandey/.gemini/antigravity/scratch/whatsapp-scheduler-android
git init -b main
git add .
git commit -m "feat: initial Android Option 2 WhatsApp Scheduler"
git remote add origin https://github.com/YOUR_USERNAME/whatsapp-scheduler-android.git
git push -u origin main
git tag v1.0.0
git push origin v1.0.0
```

After ~3–5 minutes:
- Download **`WhatsApp-Scheduler-Android.apk`** from **Actions → Build Android APK** or from **Releases** (when pushing a `v*` tag).

*(Tip: Replace the debug signing config in `app/build.gradle.kts` with your own release keystore before distributing widely.)*

---

## What Users Do on Their Phone

1. Download & install `WhatsApp-Scheduler-Android.apk` (allow **Install from this source** once).
2. Allow **Notifications**, tap **Unrestricted Battery**, and tap **Exact Alarms** (guided by buttons in the app).
3. Tap **Link WhatsApp** → enter their own phone number → the **8-digit code** copies automatically → paste into **WhatsApp → Linked Devices → Link a Device → Link with phone number instead**.
4. Tap **+**, enter the recipient's number, message, and daily time → **Save**.

From then on, messages send **silently even when the phone is locked**.

---

## Dynamic Message Placeholders
- `{{date}}` → `26 Dec 2026`
- `{{day}}` → `Saturday`
- `{{time}}` → `09:00 AM`
- `{{iso_date}}` → `2026-12-26`
