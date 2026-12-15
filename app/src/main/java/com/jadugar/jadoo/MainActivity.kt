package com.jadugar.jadoo

import android.app.AppOpsManager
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
import androidx.compose.foundation.background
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
class Data(val logs: List<Entry>, val usage: List<Pair<String, Long>>, val sess: List<Sess>, val apps: List<AppRow>)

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

@Suppress("DEPRECATION")
fun load(c: Context): Data {
    val pm = c.packageManager; val um = c.getSystemService(UsageStatsManager::class.java); val now = System.currentTimeMillis(); val s0 = dayStart()
    val usage = um.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, s0, now).filter { it.totalTimeInForeground > 0 && it.packageName != c.packageName }
        .groupBy { it.packageName }.map { (k, v) -> Store.label(c, k) to v.sumOf { it.totalTimeInForeground } }.sortedByDescending { it.second }
    val ev = um.queryEvents(s0, now); val e = UsageEvents.Event(); val open = HashMap<String, Long>(); val out = ArrayList<Sess>(); val cache = HashMap<String, String>()
    fun nm(k: String) = cache.getOrPut(k) { Store.label(c, k) }
    while (ev.hasNextEvent()) {
        ev.getNextEvent(e); val k = e.packageName; if (k == c.packageName) continue
        if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) open[k] = e.timeStamp
        else if (e.eventType == UsageEvents.Event.ACTIVITY_PAUSED) { val s = open.remove(k); if (s != null && e.timeStamp - s >= 1000) out += Sess(nm(k), s, e.timeStamp, false) }
    }
    open.forEach { (k, s) -> out += Sess(nm(k), s, now, true) }
    val apps = pm.getInstalledApplications(0).filter { pm.getLaunchIntentForPackage(it.packageName) != null }.map {
        val sys = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val inst = try { pm.getPackageInfo(it.packageName, 0).firstInstallTime } catch (x: Exception) { 0L }
        AppRow(it.packageName, it.loadLabel(pm).toString(), inst, sys, !sys && pm.getInstallerPackageName(it.packageName) != "com.android.vending")
    }.sortedBy { it.name.lowercase() }
    return Data(Store.logs(c), usage, out.sortedByDescending { it.start }, apps)
}

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Violet, background = Bg, surface = CardC)) { Root(tick) } }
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
        if (!ok || !usage) Setup(usage) { Store.p(c).edit().putBoolean("ok", true).apply(); ok = true; c.startForegroundService(Intent(c, MonitorService::class.java)) }
        else Home()
    }
}

@Composable
fun Panel(m: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(m.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CardC).padding(16.dp), content = content)

@Composable fun H(t: String) = Text(t, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Gold, modifier = Modifier.padding(top = 6.dp))

@Composable
fun KV(k: String, v: String, warn: Boolean? = null) = Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
    Text(k, Modifier.weight(1f), color = White.copy(.7f))
    Text(v, color = when (warn) { true -> Red; false -> Green; null -> White }, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Stat(label: String, value: String, m: Modifier) = Column(m.clip(RoundedCornerShape(18.dp)).background(CardC).padding(14.dp)) {
    Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold); Text(label, fontSize = 12.sp, color = White.copy(.7f))
}

@Composable
fun Setup(usage: Boolean, onAgree: () -> Unit) {
    val c = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(24.dp)); Text("🎩", fontSize = 56.sp)
        Text("Jadugar ka Jadoo", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Gold)
        Text("Tournament fair-play monitor", color = White.copy(.7f))
        Panel {
            Text("This app records, during the tournament:", fontWeight = FontWeight.SemiBold, color = Gold)
            listOf("📦 Installed, new and removed apps", "▶️ Which app is open, and when", "⏱ Screen time per app", "🔌 USB devices, USB debugging, charging", "🔁 Phone restarts and app stop/start gaps", "🛡 Root, developer options, VPN checks")
                .forEach { Text(it, color = White, modifier = Modifier.padding(top = 6.dp)) }
            Text("It never reads messages, photos or browsing.", color = White.copy(.6f), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
        OutlinedButton({ c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) { Text(if (usage) "✅ Usage access granted" else "1. Grant Usage Access", color = Gold) }
        Button(onAgree, Modifier.fillMaxWidth().height(52.dp), enabled = usage, shape = RoundedCornerShape(16.dp)) { Text("2. I agree – start monitoring", fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun Home() {
    val c = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var d by remember { mutableStateOf<Data?>(null) }
    LaunchedEffect(Unit) { while (true) { d = withContext(Dispatchers.Default) { load(c) }; delay(5000) } }
    Scaffold(containerColor = Color.Transparent, bottomBar = {
        NavigationBar(containerColor = CardC) {
            listOf("🏠" to "Home", "📊" to "Usage", "⏱" to "Timeline", "📦" to "Apps", "📜" to "Logs").forEachIndexed { i, t ->
                NavigationBarItem(tab == i, { tab = i }, icon = { Text(t.first, fontSize = 20.sp) }, label = { Text(t.second, fontSize = 11.sp) })
            }
        }
    }) { p ->
        Box(Modifier.padding(p).padding(horizontal = 16.dp)) {
            val x = d
            if (x == null) Text("Loading…", color = White, modifier = Modifier.padding(24.dp))
            else when (tab) { 0 -> HomeTab(x); 1 -> UsageTab(x); 2 -> TimelineTab(x); 3 -> AppsTab(x); else -> LogsTab(x) }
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("🎩 Jadugar ka Jadoo", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Gold)
        Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF14532D)).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Green)); Spacer(Modifier.width(8.dp)); Text("Monitoring active", color = White, fontWeight = FontWeight.SemiBold)
        }
        Panel {
            Text("Phone running for (since last restart)", color = White.copy(.7f), fontSize = 13.sp)
            Text(uptime(now - boot), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Gold)
            Text("Last restart: ${df.format(Date(boot))}", color = White)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Apps installed", d.apps.size.toString(), Modifier.weight(1f)); Stat("Screen time today", dur(d.usage.sumOf { it.second }), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Apps used today", d.usage.size.toString(), Modifier.weight(1f)); Stat("Events logged", d.logs.size.toString(), Modifier.weight(1f))
        }
        H("Device")
        Panel {
            KV("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"); KV("Model", "${Build.MANUFACTURER} ${Build.MODEL}")
            KV("Rooted", if (root) "YES ⚠️" else "No ✅", root)
        }
        H("Fair-play checks")
        Panel {
            KV("Developer options", if (dev) "ON" else "Off", dev); KV("USB debugging", if (adb) "ON" else "Off", adb)
            KV("USB devices connected", usb.toString(), usb > 0)
            KV("Power / USB", when (plug) { 0 -> "Not plugged"; 1 -> "AC charger"; 2 -> "USB (PC?)"; else -> "Wireless" }, plug == 2)
            KV("VPN active", if (vpn) "YES" else "No", vpn); KV("Accessibility services", acc.toString(), acc > 0)
            KV("Sideloaded apps", d.apps.count { it.sideload }.toString(), d.apps.any { it.sideload })
            KV("USB events logged", d.logs.count { it.type.startsWith("USB_") }.toString())
        }
        Text("Root check looks for common signs and is not 100% certain.", color = White.copy(.5f), fontSize = 12.sp)
    }
}

@Composable
fun UsageTab(d: Data) {
    val max = (d.usage.firstOrNull()?.second ?: 1L).toFloat()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { H("📊 All apps used today"); Text("${d.usage.size} apps · total ${dur(d.usage.sumOf { it.second })}", color = White.copy(.7f)) }
        items(d.usage) { (n, ms) ->
            Panel { Row { Text(n, Modifier.weight(1f), color = White); Text(dur(ms), color = Gold, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { ms / max }, Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = Violet, trackColor = White.copy(.1f)) }
        }
    }
}

@Composable
fun TimelineTab(d: Data) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { H("⏱ App timeline (today)"); Text("${d.sess.size} sessions · newest first. Each row: app opened → closed.", color = White.copy(.7f)) }
        items(d.sess) { s ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(4.dp).height(42.dp).clip(CircleShape).background(if (s.open) Green else Violet)); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.name, color = White, fontWeight = FontWeight.SemiBold)
                    Text("${tf.format(Date(s.start))} → ${if (s.open) "now (open)" else tf.format(Date(s.end))}", color = White.copy(.7f), fontSize = 13.sp)
                }
                Text(dur(s.end - s.start), color = Gold, fontWeight = FontWeight.SemiBold)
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
