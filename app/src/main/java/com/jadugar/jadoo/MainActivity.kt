package com.jadugar.jadoo

import android.Manifest
import android.app.AppOpsManager
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextAlign
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

val Bg = Color(0xFF0F0A1F); val CardC = Color(0xFF1C1433); val Gold = Color(0xFFFFC857); val Violet = Color(0xFF8B5CF6)
val Red = Color(0xFFF87171); val Green = Color(0xFF4ADE80); val White = Color.White

data class Sess(val name: String, val start: Long, val end: Long, val open: Boolean)
data class AppRow(val pkg: String, val name: String, val installed: Long, val system: Boolean, val sideload: Boolean)
data class BatPt(val ts: Long, val pct: Int, val chg: Boolean)
class Data(val logs: List<Entry>, val usage: List<Pair<String, Long>>, val sess: List<Sess>, val apps: List<AppRow>, val bat: List<BatPt>, val loc: List<Entry>, val installs: Int, val removed: Int)

fun hasUsage(c: Context): Boolean {
    @Suppress("DEPRECATION")
    val m = (c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
    return m == AppOpsManager.MODE_ALLOWED
}

fun dayStart() = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
fun dur(ms: Long) = if (ms < 60000) "${ms / 1000}s" else "${ms / 3600000}h ${ms / 60000 % 60}m"
fun uptime(ms: Long) = "${ms / 86400000}d %02d:%02d:%02d".format(ms / 3600000 % 24, ms / 60000 % 60, ms / 1000 % 60)
val tf = SimpleDateFormat("HH:mm:ss", Locale.getDefault()); val df = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

fun isRooted() = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/app/Superuser.apk", "/data/local/bin/su", "/data/adb/magisk").any { File(it).exists() } || Build.TAGS?.contains("test-keys") == true

fun kernel() = "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})"
fun prop(n: String) = try { Runtime.getRuntime().exec(arrayOf("getprop", n)).inputStream.bufferedReader().readText().trim() } catch (e: Exception) { "" }

@Suppress("DEPRECATION", "MissingPermission")
fun netInfo(c: Context): Pair<String, String> {
    val cm = c.getSystemService(ConnectivityManager::class.java); val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val link = when { caps == null -> "Offline"; caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"; caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"; caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"; else -> "Other" }
    val tm = c.getSystemService(TelephonyManager::class.java)
    val ok = c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    val gen = if (ok) when (tm.dataNetworkType) { 20 -> "5G"; 13 -> "4G"; 15, 10, 9, 8, 3 -> "3G"; 1, 2 -> "2G"; else -> "" } else ""
    val carrier = tm.networkOperatorName.orEmpty()
    val sims = if (ok) (c.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList ?: emptyList()).joinToString("; ") { "SIM${it.simSlotIndex + 1}: ${it.carrierName}" }.ifBlank { "No SIM" } else "Allow phone permission to see SIMs"
    return Pair(link + (if (carrier.isNotBlank()) " · $carrier $gen" else "").trimEnd() + (if (tm.isNetworkRoaming) " (roaming)" else ""), sims)
}

/** Time per app, counting only the part of each session that falls inside the window (from..now). */
fun usageOf(s: List<Sess>, from: Long = 0L): List<Pair<String, Long>> {
    val now = System.currentTimeMillis()
    return s.groupBy { it.name }.map { (k, v) -> k to v.sumOf { maxOf(0L, minOf(it.end, now) - maxOf(it.start, from)) } }
        .filter { it.second > 0 }.sortedByDescending { it.second }
}

@Suppress("DEPRECATION")
fun load(c: Context): Data {
    val pm = c.packageManager; val um = c.getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis()
    // Foreground time: only ONE app counts at a time, and nothing counts while the screen is off.
    val ev = um.queryEvents(now - 7 * 86400000L, now); val e = UsageEvents.Event(); val out = ArrayList<Sess>(); val cache = HashMap<String, String>()
    fun nm(k: String) = cache.getOrPut(k) { Store.label(c, k) }
    var cur: String? = null; var curStart = 0L
    fun close(t: Long) { val k = cur; if (k != null && t - curStart >= 1000) out += Sess(nm(k), curStart, t, false); cur = null }
    while (ev.hasNextEvent()) {
        ev.getNextEvent(e); val k = e.packageName; val t = e.timeStamp
        when (e.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> if (cur != k) { close(t); cur = k; curStart = t }
            UsageEvents.Event.ACTIVITY_PAUSED -> if (cur == k) close(t)
            16, 26, 27 -> close(t)   // screen off, shutdown, startup
        }
    }
    val screenOn = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    val openK = cur
    if (openK != null && screenOn) out += Sess(nm(openK), curStart, now, true)
    val sess = out.sortedByDescending { it.start }
    val apps = pm.getInstalledApplications(0).filter { pm.getLaunchIntentForPackage(it.packageName) != null }.map {
        val sys = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val inst = try { pm.getPackageInfo(it.packageName, 0).firstInstallTime } catch (x: Exception) { 0L }
        AppRow(it.packageName, it.loadLabel(pm).toString(), inst, sys, !sys && pm.getInstallerPackageName(it.packageName) != "com.android.vending")
    }.sortedBy { it.name.lowercase() }
    val all = Store.logs(c)
    val bat = all.filter { it.type == "BATTERY" }.mapNotNull { x -> x.detail.substringBefore("%").toIntOrNull()?.let { BatPt(x.ts, it, x.detail.contains("⚡")) } }.sortedBy { it.ts }
    return Data(all.filter { it.type != "BATTERY" && it.type != "LOCATION" }.take(1500), usageOf(sess, now - 86400000L), sess, apps, bat, all.filter { it.type == "LOCATION" }.take(300), all.count { it.type == "APP_INSTALLED" }, all.count { it.type == "APP_REMOVED" })
}

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Violet, background = Bg, surface = CardC)) { Root(tick) } }
    }
    override fun onRequestPermissionsResult(code: Int, perms: Array<String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 2 && Store.p(this).getBoolean("ok", false)) { stopService(Intent(this, MonitorService::class.java)); startForegroundService(Intent(this, MonitorService::class.java)) }
    }
    override fun onResume() {
        super.onResume(); tick++
        if (Store.p(this).getBoolean("ok", false) && hasUsage(this)) startForegroundService(Intent(this, MonitorService::class.java))
    }
}

@Composable
fun Root(tick: Int) {
    val c = LocalContext.current
    var ok by remember(tick) { mutableStateOf(Store.p(c).getBoolean("ok", false)) }
    val usage = remember(tick) { hasUsage(c) }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A1458), Bg)))) {
        if (!ok || !usage) Setup(usage) { nm, calls -> Store.p(c).edit().putBoolean("ok", true).putBoolean("calls", calls).putString("player", nm.trim()).apply(); ok = true; c.startForegroundService(Intent(c, MonitorService::class.java)) }
        else Home()
    }
}

@Composable
fun Panel(m: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(m.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CardC).padding(16.dp), content = content)

@Composable fun H(t: String) = Text(t, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Gold, modifier = Modifier.padding(top = 6.dp))

@Composable
fun KV(k: String, v: String, warn: Boolean? = null, onClick: (() -> Unit)? = null) = Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable { onClick() } else Modifier).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(k, Modifier.weight(1f), color = White.copy(.7f))
    Text(v, Modifier.widthIn(max = 210.dp), color = when (warn) { true -> Red; false -> Green; null -> White }, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, textAlign = TextAlign.End)
    if (onClick != null) Text("  ›", color = Gold, fontWeight = FontWeight.Bold)
}

@Composable
fun HistoryDialog(title: String, lines: List<String>, close: () -> Unit) = AlertDialog(onDismissRequest = close, confirmButton = { TextButton(close) { Text("Close") } }, title = { Text(title) },
    text = { if (lines.isEmpty()) Text("Nothing recorded yet.") else LazyColumn(Modifier.heightIn(max = 380.dp)) { items(lines) { Text(it, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp)) } } })

@Composable
fun Stat(label: String, value: String, m: Modifier) = Column(m.clip(RoundedCornerShape(18.dp)).background(CardC).padding(14.dp)) {
    Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold); Text(label, fontSize = 12.sp, color = White.copy(.7f))
}

@Composable
fun Setup(usage: Boolean, onAgree: (String, Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var callOk by remember { mutableStateOf(false) }
    val c = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(24.dp)); Text("🎩", fontSize = 56.sp)
        Text("Jadugar ka Jadoo", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Gold)
        Text("Tournament fair-play monitor", color = White.copy(.7f))
        Panel {
            Text("This app records, during the tournament:", fontWeight = FontWeight.SemiBold, color = Gold)
            listOf("📦 Installed, new and removed apps", "▶️ Which app is open, and when", "⏱ Screen time per app", "🔌 USB devices, USB debugging, charging", "🔁 Phone restarts and app stop/start gaps", "🛡 Root, developer options, VPN checks", "☁️ Logs are sent to the tournament organizer every 10 seconds", "📍 Location: one reading per hour, plus a reading whenever the organizer requests one (your phone shows its location indicator briefly), SIM and network", "⚙️ Kernel and system build changes", "🆔 A device ID that identifies this phone")
                .forEach { Text(it, color = White, modifier = Modifier.padding(top = 6.dp)) }
            Text("It never reads messages, photos or browsing.", color = White.copy(.6f), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Panel {
            Text("📞 Call monitoring (optional)", fontWeight = FontWeight.SemiBold, color = Gold)
            Text("If you tick the box, the organizer receives call events (ringing, answered, missed, outgoing, ended with duration), the other person's phone number and saved contact name, and the start and end of WhatsApp, Discord or Telegram calls with the app on screen. Call audio is never recorded. You may decline by leaving it unticked.", color = White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(callOk, { callOk = it }); Text("I agree to call monitoring", color = White) }
        }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Your player name / ID") })
        if (name.isNotBlank()) Text("Your Device ID: ${Store.deviceCode(c)}", color = Gold, fontWeight = FontWeight.SemiBold)
        OutlinedButton({ c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) { Text(if (usage) "✅ Usage access granted" else "1. Grant Usage Access", color = Gold) }
        OutlinedButton({ (c as ComponentActivity).requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_PHONE_STATE) + (if (callOk) arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS) else emptyArray<String>()), 2) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("Allow location & phone info", color = Gold) }
        Button({ onAgree(name, callOk) }, Modifier.fillMaxWidth().height(52.dp), enabled = usage && name.isNotBlank(), shape = RoundedCornerShape(16.dp)) { Text("2. I agree – start monitoring", fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun Home() {
    val c = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var d by remember { mutableStateOf<Data?>(null) }
    var win by remember { mutableIntStateOf(24) }
    LaunchedEffect(Unit) { while (true) { d = withContext(Dispatchers.Default) { load(c) }; delay(5000) } }
    Scaffold(containerColor = Color.Transparent, bottomBar = {
        NavigationBar(containerColor = CardC) {
            listOf("🏠" to "Home", "📊" to "Usage", "⏱" to "Timeline", "🔋" to "Battery", "📦" to "Apps", "📜" to "Logs").forEachIndexed { i, t ->
                NavigationBarItem(tab == i, { tab = i }, icon = { Text(t.first, fontSize = 20.sp) }, label = { Text(t.second, fontSize = 10.sp) })
            }
        }
    }) { p ->
        Box(Modifier.padding(p).padding(horizontal = 16.dp)) {
            val x = d
            if (x == null) Text("Loading…", color = White, modifier = Modifier.padding(24.dp))
            else when (tab) { 0 -> HomeTab(x); 1 -> UsageTab(x, win) { win = it }; 2 -> TimelineTab(x, win) { win = it }; 3 -> BatteryTab(x, win) { win = it }; 4 -> AppsTab(x); else -> LogsTab(x) }
        }
    }
}

@Composable
fun HomeTab(d: Data) {
    val c = LocalContext.current
    val boot = remember { System.currentTimeMillis() - SystemClock.elapsedRealtime() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val dev = Settings.Global.getInt(c.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    val adb = Settings.Global.getInt(c.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    val usb = c.getSystemService(UsbManager::class.java).deviceList.size
    val plug = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra("plugged", 0) ?: 0
    val cm = c.getSystemService(ConnectivityManager::class.java)
    val vpn = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    val acc = (Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(":").count { it.isNotBlank() }
    val root = isRooted()
    val vboot = remember { prop("ro.boot.verifiedbootstate").ifBlank { "unknown" } }
    var hist by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    fun show(title: String, vararg types: String) {
        hist = title to (d.logs + d.loc).sortedByDescending { it.ts }.filter { it.type in types }.map { (if (types.size > 1) it.type.replace("_", " ") + ": " else "").let { p -> "${it.time}  $p${it.detail}" } }
    }
    hist?.let { HistoryDialog(it.first, it.second) { hist = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("🎩 Jadugar ka Jadoo", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Gold)
        Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF14532D)).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Green)); Spacer(Modifier.width(8.dp)); Text("Monitoring active", color = White, fontWeight = FontWeight.SemiBold)
        }
        Panel {
            Text("Your Device ID", color = White.copy(.7f), fontSize = 13.sp)
            Text(Store.deviceCode(c), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold)
            Text("Player: ${Store.p(c).getString("player", "") ?: ""}. This ID stays the same after reinstalling the app.", color = White.copy(.6f), fontSize = 12.sp)
            TextButton({ (c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("device id", Store.deviceCode(c))) }) { Text("Copy ID", color = Gold) }
        }
        Panel {
            Text("Phone running for (since last restart)", color = White.copy(.7f), fontSize = 13.sp)
            Text(uptime(now - boot), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Gold)
            Text("Last restart: ${df.format(Date(boot))}", color = White)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Apps installed", d.apps.size.toString(), Modifier.weight(1f)); Stat("Screen time (24 h)", dur(d.usage.sumOf { it.second }), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Apps used (24 h)", d.usage.size.toString(), Modifier.weight(1f)); Stat("Events logged", d.logs.size.toString(), Modifier.weight(1f))
        }
        H("Restart history")
        Panel {
            val rs = d.logs.filter { it.type == "PHONE_REBOOT" || it.type == "PHONE_LAST_RESTART" }.take(8)
            if (rs.isEmpty()) Text("No restarts recorded yet.", color = White.copy(.6f))
            rs.forEach { Text("• ${it.detail}", color = White, fontSize = 13.sp, modifier = Modifier.padding(vertical = 3.dp)) }
        }
        H("Device")
        Panel {
            KV("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"); KV("Model", "${Build.MANUFACTURER} ${Build.MODEL}")
            KV("Kernel", kernel()) { show("Kernel & system build history", "KERNEL", "SYSTEM_BUILD", "VERIFIED_BOOT") }
            KV("Security patch", Build.VERSION.SECURITY_PATCH); KV("Build", Build.VERSION.INCREMENTAL)
            KV("Verified boot", vboot, vboot == "orange" || vboot == "red") { show("Kernel & system build history", "KERNEL", "SYSTEM_BUILD", "VERIFIED_BOOT") }
            KV("Rooted", if (root) "YES ⚠️" else "No ✅", root) { show("Root check history", "ROOT") }
        }
        H("Network & SIM")
        Panel {
            val ni = remember(now / 5000) { netInfo(c) }
            KV("Connection", ni.first) { show("Network history", "NETWORK") }
            KV("SIM cards", ni.second) { show("SIM history", "SIM") }
        }
        H("Location")
        Panel {
            val fine = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val last = d.loc.firstOrNull()
            KV("Permission", if (fine) "Granted" else "Not granted", !fine) { show("Location history", "LOCATION", "LOCATION_LIVE", "LOCATION_SETTING") }
            if (last != null) {
                KV("Last fix", last.time); Text(last.detail, color = White, fontSize = 13.sp)
                Button({ val q = last.detail.substringBefore(" ±"); c.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:$q?q=$q"))) }, Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(14.dp)) { Text("Open in Maps") }
            } else Text("No location recorded yet.", color = White.copy(.6f))
            if (!fine) Button({ (c as ComponentActivity).requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 2) }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Allow location") }
            else OutlinedButton({ c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${c.packageName}"))) }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Set to 'Allow all the time'", color = Gold) }
        }
        H("Fair-play checks (tap any row for history)")
        Panel {
            KV("Developer options", if (dev) "ON" else "Off", dev) { show("Developer options history", "DEV_OPTIONS") }
            KV("USB debugging", if (adb) "ON" else "Off", adb) { show("USB debugging history", "USB_DEBUGGING") }
            KV("USB devices connected", usb.toString(), usb > 0) { show("USB connection history", "USB_ATTACHED", "USB_DETACHED", "USB_PRESENT") }
            KV("Power / USB", when (plug) { 0 -> "Not plugged"; 1 -> "AC charger"; 2 -> "USB (PC?)"; else -> "Wireless" }, plug == 2) { show("Charger / USB power history", "POWER_CONNECTED", "POWER_DISCONNECTED") }
            KV("VPN active", if (vpn) "YES" else "No", vpn) { show("VPN history", "VPN") }
            KV("Accessibility services", acc.toString(), acc > 0) { show("Accessibility history", "ACCESSIBILITY") }
            KV("Apps installed (while monitoring)", d.installs.toString()) { show("Apps installed", "APP_INSTALLED") }
            KV("Apps removed (while monitoring)", d.removed.toString(), d.removed > 0) { show("Apps removed", "APP_REMOVED") }
            KV("Call monitoring", if (Store.p(c).getBoolean("calls", false)) "ON" else "Off") { show("Call history", "CALL_RINGING", "CALL_ANSWERED", "CALL_MISSED", "CALL_OUTGOING", "CALL_ENDED", "VOIP_CALL_START", "VOIP_CALL_END") }
            KV("Sideloaded apps", d.apps.count { it.sideload }.toString(), d.apps.any { it.sideload }) { hist = "Sideloaded apps" to d.apps.filter { it.sideload }.map { "${it.name} (${it.pkg})" } }
        }
        Text("Root check looks for common signs and is not 100% certain.", color = White.copy(.5f), fontSize = 12.sp)
    }
}

@Composable
fun WinChips(win: Int, set: (Int) -> Unit) = Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    listOf(24 to "Last 24 h", 72 to "3 days", 168 to "7 days").forEach { (h, t) -> FilterChip(win == h, { set(h) }, label = { Text(t) }) }
}

@Composable
fun UsageTab(d: Data, win: Int, set: (Int) -> Unit) {
    val cut = System.currentTimeMillis() - win * 3600000L
    val u = usageOf(d.sess, cut); val max = (u.firstOrNull()?.second ?: 1L).toFloat()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { H("📊 Apps used (rolling window)"); Text("${u.size} apps · total ${dur(u.sumOf { it.second })}", color = White.copy(.7f)); WinChips(win, set) }
        items(u) { (n, ms) ->
            Panel { Row { Text(n, Modifier.weight(1f), color = White); Text(dur(ms), color = Gold, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { ms / max }, Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = Violet, trackColor = White.copy(.1f)) }
        }
    }
}

@Composable
fun TimelineTab(d: Data, win: Int, set: (Int) -> Unit) {
    val s = d.sess.filter { it.end >= System.currentTimeMillis() - win * 3600000L }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { H("⏱ App timeline"); Text("${s.size} sessions in the last ${if (win == 24) "24 hours" else "${win / 24} days"} (rolling, newest first). Includes this app itself.", color = White.copy(.7f)); WinChips(win, set) }
        items(s) { x ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(4.dp).height(42.dp).clip(CircleShape).background(if (x.open) Green else Violet)); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(x.name, color = White, fontWeight = FontWeight.SemiBold)
                    Text("${tf.format(Date(x.start))} → ${if (x.open) "now (open)" else tf.format(Date(x.end))}", color = White.copy(.7f), fontSize = 13.sp)
                }
                Text(dur(x.end - x.start), color = Gold, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun BatteryTab(d: Data, win: Int, set: (Int) -> Unit) {
    val c = LocalContext.current; val now = System.currentTimeMillis(); val from = now - win * 3600000L
    val pts = d.bat.filter { it.ts >= from }
    val types = setOf("POWER_CONNECTED", "POWER_DISCONNECTED", "PHONE_REBOOT", "BATTERY_LOW", "BATTERY_CRITICAL")
    val ev = d.logs.filter { it.ts >= from && it.type in types }
    val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val cur = (i?.getIntExtra("level", 0) ?: 0) * 100 / (i?.getIntExtra("scale", 100) ?: 100); val chg = (i?.getIntExtra("plugged", 0) ?: 0) != 0
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            H("🔋 Battery report")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Stat("Now", "$cur%" + if (chg) " ⚡" else "", Modifier.weight(1f)); Stat("Lowest", "${pts.minOfOrNull { it.pct } ?: cur}%", Modifier.weight(1f)) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Stat("Charger connected", ev.count { it.type == "POWER_CONNECTED" }.toString() + "×", Modifier.weight(1f)); Stat("Phone restarts", ev.count { it.type == "PHONE_REBOOT" }.toString(), Modifier.weight(1f)) }
            WinChips(win, set)
            Spacer(Modifier.height(10.dp))
            Panel {
                Text("Battery % over time  (green = charging, red line = restart)", color = White.copy(.7f), fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                if (pts.size < 2) Text("Collecting battery data… the graph fills in as time passes.", color = White.copy(.5f))
                else {
                    Row(Modifier.fillMaxWidth().height(200.dp)) {
                        Column(Modifier.fillMaxHeight().padding(end = 6.dp), verticalArrangement = Arrangement.SpaceBetween) { listOf("100%", "50%", "0%").forEach { Text(it, color = White.copy(.6f), fontSize = 10.sp) } }
                        Canvas(Modifier.weight(1f).fillMaxHeight()) {
                            val w = size.width; val h = size.height
                            fun x(t: Long) = (t - from).toFloat() / (now - from) * w
                            fun y(p: Int) = h - p / 100f * h
                            listOf(0, 50, 100).forEach { drawLine(White.copy(.15f), Offset(0f, y(it)), Offset(w, y(it)), 1f) }
                            for (k in 0 until pts.size - 1) if (pts[k].chg) drawRect(Green.copy(.2f), Offset(x(pts[k].ts), 0f), Size(x(pts[k + 1].ts) - x(pts[k].ts), h))
                            ev.filter { it.type == "PHONE_REBOOT" }.forEach { drawLine(Red, Offset(x(it.ts), 0f), Offset(x(it.ts), h), 3f) }
                            val path = Path(); pts.forEachIndexed { n, q -> if (n == 0) path.moveTo(x(q.ts), y(q.pct)) else path.lineTo(x(q.ts), y(q.pct)) }
                            drawPath(path, Gold, style = Stroke(width = 4f))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(df.format(Date(from)), color = White.copy(.5f), fontSize = 10.sp); Text("now", color = White.copy(.5f), fontSize = 10.sp) }
                }
            }
            H("Charger, restart and low-battery events")
        }
        items(ev) { e ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colorFor(e.type))); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text(e.type.replace("_", " "), color = White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Text(e.detail, color = White.copy(.7f), fontSize = 12.sp) }
                Text(e.time, color = White.copy(.5f), fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun AppsTab(d: Data) {
    var q by remember { mutableStateOf("") }; var f by remember { mutableIntStateOf(0) }
    val list = d.apps.filter { (f == 0 || (f == 1 && !it.system) || (f == 2 && it.sideload)) && (it.name.contains(q, true) || it.pkg.contains(q, true)) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            H("📦 Installed apps: ${d.apps.size}")
            Text("${d.apps.count { !it.system }} user · ${d.apps.count { it.system }} system · ${d.apps.count { it.sideload }} sideloaded", color = White.copy(.7f))
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Search apps") })
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "User", "Sideloaded").forEachIndexed { i, t -> FilterChip(f == i, { f = i }, label = { Text(t) }) }
            }
        }
        items(list) { a ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.name, color = White, fontWeight = FontWeight.SemiBold)
                    Text(a.pkg, color = White.copy(.5f), fontSize = 11.sp)
                    Text("Installed ${df.format(Date(a.installed))}", color = White.copy(.7f), fontSize = 12.sp)
                }
                if (a.sideload) Text("SIDELOAD", color = Red, fontSize = 11.sp, fontWeight = FontWeight.Bold) else if (a.system) Text("SYSTEM", color = White.copy(.4f), fontSize = 11.sp)
            }
        }
    }
}

fun colorFor(t: String) = when {
    listOf("REMOVED", "GAP", "USB", "REBOOT", "STOPPED", "DEBUG").any { t.contains(it) } -> Red
    t.contains("INSTALLED") -> Gold
    t == "APP_OPENED" || t == "APP_STARTED" -> Green
    else -> Violet
}

@Composable
fun LogsTab(d: Data) {
    val c = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            H("📜 Event logs (${d.logs.size})")
            Panel {
                Text(if (Config.SUPABASE_URL.startsWith("PASTE")) "☁️ Cloud upload: NOT set up" else "☁️ Uploading to organizer every 10s (sent ${Store.p(c).getInt("upIdx", 0)} lines)", color = Gold, fontSize = 13.sp)
                Text("Saved on this phone at:", color = White.copy(.7f), fontSize = 12.sp)
                Text(Store.path(c), color = White, fontSize = 12.sp)
                Text("Open Files app → Android → data → com.jadugar.jadoo → files → log.txt", color = White.copy(.5f), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                Button({
                    val t = d.logs.joinToString("\n") { "${it.time}  ${it.type}  ${it.detail}" }
                    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Share logs"))
                }, Modifier.fillMaxWidth().padding(top = 10.dp), shape = RoundedCornerShape(14.dp)) { Text("Share / copy logs") }
            }
        }
        items(d.logs) { e ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colorFor(e.type))); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.type, fontWeight = FontWeight.SemiBold, color = White, fontSize = 14.sp)
                    if (e.detail.isNotBlank()) Text(e.detail, color = White.copy(.7f), fontSize = 13.sp)
                }
                Text(e.time, color = White.copy(.5f), fontSize = 11.sp)
            }
        }
    }
}
