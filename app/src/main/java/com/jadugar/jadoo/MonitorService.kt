package com.jadugar.jadoo

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import java.util.Locale
import android.media.AudioManager
import android.provider.Settings
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.Date
import kotlin.math.abs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (Store.p(c).getBoolean("ok", false)) c.startForegroundService(Intent(c, MonitorService::class.java))
    }
}

class MonitorService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var last = System.currentTimeMillis()
    private var adb = -1
    private var n = 0
    private var lastPct = -1; private var lastChg = false; private var lowF = false; private var critF = false
    private fun battery() {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val lv = i.getIntExtra("level", -1); if (lv < 0) return
        val pct = lv * 100 / i.getIntExtra("scale", 100); val chg = i.getIntExtra("plugged", 0) != 0
        Store.p(this).edit().putInt("lastPct", pct).apply()
        if (pct != lastPct || chg != lastChg) { Store.log(this, "BATTERY", "$pct%" + if (chg) " ⚡" else ""); lastPct = pct; lastChg = chg }
        if (pct <= 15 && !chg && !lowF) { Store.log(this, "BATTERY_LOW", "$pct% (low)"); lowF = true }
        if (pct <= 5 && !chg && !critF) { Store.log(this, "BATTERY_CRITICAL", "$pct% (about to die)"); critF = true }
        if (chg || pct > 20) lowF = false
        if (chg || pct > 10) critF = false
    }
    private val seen = HashMap<String, String>()
    /** Logs the first value, and every later change as "old -> new" (remembered across restarts). */
    private fun watch(k: String, v: String) {
        val p = Store.p(this); val old = p.getString("w_$k", null)
        if (old != v) { Store.log(this, k, if (old == null) v else "$old -> $v"); p.edit().putString("w_$k", v).apply() }
    }
    // ---- Location: one reading per hour plus on-demand readings. Nothing keeps running in between. ----
    private var locBusy = false
    private var liveNow = -1L
    private val pendingLive = ArrayDeque<Long>()
    private val prov = HashMap<String, Boolean>()
    private fun canLocate() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun fmtLoc(l: Location, cached: Boolean) = String.format(Locale.US, "%.5f,%.5f ±%dm (%s%s)", l.latitude, l.longitude, l.accuracy.toInt(), l.provider,
        if (cached) ", cached ${(System.currentTimeMillis() - l.time) / 60000} min" else "")
    private fun doneIds() = (Store.p(this).getString("liveDone", "") ?: "").split(",").filter { it.isNotBlank() }
    private fun markAnswered(id: Long) { Store.p(this).edit().putString("liveDone", (doneIds().takeLast(49) + id.toString()).joinToString(",")).apply() }
    /** Logs when the player switches GPS or network location on or off (no location is read, so no indicator). */
    private fun watchProviders() {
        val lm = getSystemService(LocationManager::class.java)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            val on = try { lm.isProviderEnabled(p) } catch (e: Exception) { false }
            if (prov[p] != null && prov[p] != on) Store.log(this, "LOCATION_SETTING", "$p ${if (on) "ON" else "OFF"}")
            prov[p] = on
        }
    }
    private fun liveRequest(id: Long) {
        if (doneIds().contains(id.toString()) || id == liveNow || pendingLive.contains(id)) return
        pendingLive.add(id); drainLocation()
    }
    private fun drainLocation() {
        if (locBusy) return
        val id = pendingLive.removeFirstOrNull()
        if (id != null) { runLive(id); return }
        if (canLocate() && System.currentTimeMillis() - Store.p(this).getLong("lastHourly", 0L) >= 3600000L) runHourly()
    }
    private fun runLive(id: Long) {
        locBusy = true; liveNow = id
        if (!canLocate()) { endLive(id, "unavailable (permission denied)"); return }
        LocationHelper.oneShot(this, listOf(LocationManager.GPS_PROVIDER to 12000L, LocationManager.NETWORK_PROVIDER to 8000L), true) { l, cached ->
            endLive(id, if (l != null) fmtLoc(l, cached) else "unavailable (" + (if (prov.values.none { it }) "location off" else "no fix, timed out") + ")")
        }
    }
    private fun endLive(id: Long, d: String) {
        markAnswered(id); Store.log(this, "LOCATION_LIVE", "$id|$d"); Uploader.now(this)
        liveNow = -1L; locBusy = false; drainLocation()
    }
    private fun runHourly() {
        locBusy = true
        val p = Store.p(this); p.edit().putLong("lastHourly", System.currentTimeMillis()).apply()
        LocationHelper.oneShot(this, listOf(LocationManager.NETWORK_PROVIDER to 10000L, LocationManager.GPS_PROVIDER to 15000L), false) { l, _ ->
            if (l != null) Store.log(this, "LOCATION", fmtLoc(l, false))
            else p.edit().putLong("lastHourly", System.currentTimeMillis() - 3300000L).apply()
            locBusy = false; drainLocation()
        }
    }
    private var callMon: CallMonitor? = null
    private var voipStart = 0L
    private fun startCalls() {
        if (callMon != null || !Store.p(this).getBoolean("calls", false) || checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        callMon = CallMonitor(this).also { registerReceiver(it, IntentFilter(android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED)) }
    }
    private fun foreground(): String {
        val um = getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis()
        val ev = um.queryEvents(now - 180000, now); val e = UsageEvents.Event(); var cur = ""
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) cur = e.packageName
            else if (e.eventType == UsageEvents.Event.ACTIVITY_PAUSED && e.packageName == cur) cur = ""
        }
        return if (cur.isBlank()) "unknown" else Store.label(this, cur)
    }
    /** VoIP calls (WhatsApp, Discord, Telegram) switch the phone's audio mode to IN_COMMUNICATION. */
    private fun voipTick() {
        if (Store.p(this).getBoolean("calls", false)) {
            val inVoip = getSystemService(AudioManager::class.java).mode == AudioManager.MODE_IN_COMMUNICATION
            if (inVoip && voipStart == 0L) { voipStart = System.currentTimeMillis(); Store.log(this, "VOIP_CALL_START", "Foreground app: ${foreground()}"); Uploader.now(this) }
            else if (!inVoip && voipStart != 0L) { Store.log(this, "VOIP_CALL_END", "Lasted ${(System.currentTimeMillis() - voipStart) / 1000} s. Foreground app: ${foreground()}"); voipStart = 0L; Uploader.now(this) }
        }
        h.postDelayed({ voipTick() }, 2000)
    }

    private val rx = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> Store.log(c, "USB_ATTACHED", "${d?.productName ?: d?.deviceName} (vid ${d?.vendorId}, pid ${d?.productId})")
                UsbManager.ACTION_USB_DEVICE_DETACHED -> Store.log(c, "USB_DETACHED", d?.deviceName ?: "")
                Intent.ACTION_POWER_CONNECTED -> Store.log(c, "POWER_CONNECTED", "${plug(c)} at ${pct(c)}%")
                Intent.ACTION_POWER_DISCONNECTED -> Store.log(c, "POWER_DISCONNECTED", "at ${pct(c)}%")
            }
        }
    }

    private fun pct(c: Context): Int { val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)); return (i?.getIntExtra("level", 0) ?: 0) * 100 / (i?.getIntExtra("scale", 100) ?: 100) }

    private fun plug(c: Context) = when (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra("plugged", 0)) {
        1 -> "AC charger"; 2 -> "USB (PC or charger)"; 4 -> "Wireless"; else -> "unknown"
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("m", "Monitoring", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "m").setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Jadugar ka Jadoo").setContentText("Fair-play monitoring is active").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) {
            var t = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) t = t or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(1, n, t)
        } else startForeground(1, n)
        checkPreviousRun()
        watch("KERNEL", kernel())
        watch("SYSTEM_BUILD", "${Build.VERSION.INCREMENTAL} · patch ${Build.VERSION.SECURITY_PATCH} · bootloader ${Build.BOOTLOADER}")
        watch("VERIFIED_BOOT", prop("ro.boot.verifiedbootstate").ifBlank { "unknown" })
        Store.log(this, "APP_STARTED", "Monitoring started")
        registerReceiver(rx, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
        (getSystemService(UsbManager::class.java).deviceList.values).forEach { Store.log(this, "USB_PRESENT", it.productName ?: it.deviceName) }
        tick()
        voipTick()
    }

    /** Works out why the previous run ended (force stop, crash, reboot). */
    private fun checkPreviousRun() {
        val p = Store.p(this); val now = System.currentTimeMillis()
        val hb = p.getLong("hb", 0)
        val boot = now - SystemClock.elapsedRealtime(); val ob = p.getLong("boot", 0)
        val cnt = Settings.Global.getInt(contentResolver, "boot_count", -1); val lp = p.getInt("lastPct", -1)
        if (ob == 0L) Store.log(this, "PHONE_LAST_RESTART", "Last restart before monitoring began: ${df.format(Date(boot))} (boot #$cnt)")
        else if (abs(boot - ob) > 60000) Store.log(this, "PHONE_REBOOT", "Restarted at ${df.format(Date(boot))} (boot #$cnt)." + (if (hb > 0) " Last seen running ${tf.format(Date(hb))}." else "") + (if (lp >= 0) " Battery before restart: $lp%" + (if (lp <= 3) " - battery probably died." else ".") else ""))
        p.edit().putLong("boot", boot).apply()
        if (hb > 0 && now - hb > 45000) {
            val why = getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()
                ?.let { when (it.reason) { 10 -> "stopped by user/force stop"; 4 -> "crash"; 3 -> "low memory"; 1 -> "exited itself"; else -> "reason ${it.reason}" } } ?: "unknown"
            Store.log(this, "MONITOR_GAP", "Monitoring was OFF for ${(now - hb) / 1000}s ($why)", hb)
        }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        Store.p(this).edit().putLong("hb", now).apply()
        Store.scan(this)
        battery()
        val a = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0)
        watch("USB_DEBUGGING", if (a == 1) "ON" else "OFF")
        val ev = getSystemService(UsageStatsManager::class.java).queryEvents(last, now); val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Store.log(this, "APP_OPENED", Store.label(this, e.packageName), e.timeStamp)
                UsageEvents.Event.ACTIVITY_PAUSED -> Store.log(this, "APP_CLOSED", Store.label(this, e.packageName), e.timeStamp)
                UsageEvents.Event.SCREEN_INTERACTIVE -> Store.log(this, "SCREEN_ON", "", e.timeStamp)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> Store.log(this, "SCREEN_OFF", "", e.timeStamp)
            }
        }
        watch("ROOT", if (isRooted()) "DETECTED" else "not detected")
        watch("DEV_OPTIONS", if (Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1) "ON" else "OFF")
        val cm = getSystemService(ConnectivityManager::class.java)
        watch("VPN", if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) "ON" else "OFF")
        watch("ACCESSIBILITY", (Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(":").count { it.isNotBlank() }.toString() + " services")
        val ni = netInfo(this); watch("NETWORK", ni.first); watch("SIM", ni.second)
        watchProviders()
        drainLocation()
        startCalls()
        fun g(p: String) = if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) "yes" else "NO"
        watch("PERMISSIONS", "location=${g(Manifest.permission.ACCESS_FINE_LOCATION)}, phone=${g(Manifest.permission.READ_PHONE_STATE)}, call_log=${g(Manifest.permission.READ_CALL_LOG)}, contacts=${g(Manifest.permission.READ_CONTACTS)}, call_monitoring=${if (Store.p(this).getBoolean("calls", false)) "ON" else "off"}")
        n++
        val beat = n % 3 == 0
        Thread {
            Uploader.run(applicationContext, beat)
            if (beat) { val rid = Uploader.pollLocation(applicationContext); if (rid != null) h.post { liveRequest(rid) } }
        }.start()
        last = now
        h.postDelayed({ tick() }, 10000)
    }

    override fun onStartCommand(i: Intent?, f: Int, s: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null
    override fun onDestroy() { h.removeCallbacksAndMessages(null); try { callMon?.let { unregisterReceiver(it) } } catch (e: Exception) { }; unregisterReceiver(rx); Store.log(this, "MONITOR_STOPPED", "Service destroyed"); super.onDestroy() }
}
