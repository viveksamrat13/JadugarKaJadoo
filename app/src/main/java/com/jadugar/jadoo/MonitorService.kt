package com.jadugar.jadoo

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.*
import android.provider.Settings
import kotlin.math.abs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Store.log(c, "PHONE_BOOT", "Phone started")
        if (Store.p(c).getBoolean("ok", false)) c.startForegroundService(Intent(c, MonitorService::class.java))
    }
}

class MonitorService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var last = System.currentTimeMillis()
    private var adb = -1

    private val rx = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> Store.log(c, "USB_ATTACHED", "${d?.productName ?: d?.deviceName} (vid ${d?.vendorId}, pid ${d?.productId})")
                UsbManager.ACTION_USB_DEVICE_DETACHED -> Store.log(c, "USB_DETACHED", d?.deviceName ?: "")
                Intent.ACTION_POWER_CONNECTED -> Store.log(c, "POWER_CONNECTED", plug(c))
                Intent.ACTION_POWER_DISCONNECTED -> Store.log(c, "POWER_DISCONNECTED")
            }
        }
    }

    private fun plug(c: Context) = when (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra("plugged", 0)) {
        1 -> "AC charger"; 2 -> "USB (PC or charger)"; 4 -> "Wireless"; else -> "unknown"
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("m", "Monitoring", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "m").setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Jadugar ka Jadoo").setContentText("Fair-play monitoring is active").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
        checkPreviousRun()
        Store.log(this, "APP_STARTED", "Monitoring started")
        registerReceiver(rx, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
        (getSystemService(UsbManager::class.java).deviceList.values).forEach { Store.log(this, "USB_PRESENT", it.productName ?: it.deviceName) }
        tick()
    }

    /** Works out why the previous run ended (force stop, crash, reboot). */
    private fun checkPreviousRun() {
        val p = Store.p(this); val now = System.currentTimeMillis()
        val hb = p.getLong("hb", 0)
        val boot = now - SystemClock.elapsedRealtime(); val ob = p.getLong("boot", 0)
        if (ob != 0L && abs(boot - ob) > 60000) Store.log(this, "PHONE_REBOOT", "Restart detected")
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
        val a = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0)
        if (a != adb) { Store.log(this, "USB_DEBUGGING", if (a == 1) "ON" else "OFF"); adb = a }
        val ev = getSystemService(UsageStatsManager::class.java).queryEvents(last, now); val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.packageName == packageName) continue
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Store.log(this, "APP_OPENED", Store.label(this, e.packageName), e.timeStamp)
                UsageEvents.Event.ACTIVITY_PAUSED -> Store.log(this, "APP_CLOSED", Store.label(this, e.packageName), e.timeStamp)
                UsageEvents.Event.SCREEN_INTERACTIVE -> Store.log(this, "SCREEN_ON", "", e.timeStamp)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> Store.log(this, "SCREEN_OFF", "", e.timeStamp)
            }
        }
        last = now
        h.postDelayed({ tick() }, 15000)
    }

    override fun onStartCommand(i: Intent?, f: Int, s: Int) = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null
    override fun onDestroy() { h.removeCallbacksAndMessages(null); unregisterReceiver(rx); Store.log(this, "MONITOR_STOPPED", "Service destroyed"); super.onDestroy() }
}
