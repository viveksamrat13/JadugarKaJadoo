package com.jadugar.jadoo

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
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
import kotlinx.coroutines.delay
import java.util.Calendar

val Bg = Color(0xFF0F0A1F); val CardC = Color(0xFF1C1433); val Gold = Color(0xFFFFC857); val Violet = Color(0xFF8B5CF6)

fun hasUsage(c: Context): Boolean {
    @Suppress("DEPRECATION")
    val m = (c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
    return m == AppOpsManager.MODE_ALLOWED
}

fun topApps(c: Context): List<Pair<String, Long>> {
    val s = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
    return c.getSystemService(UsageStatsManager::class.java).queryUsageStats(UsageStatsManager.INTERVAL_DAILY, s, System.currentTimeMillis())
        .filter { it.totalTimeInForeground > 0 && it.packageName != c.packageName }
        .groupBy { it.packageName }.map { (k, v) -> Store.label(c, k) to v.sumOf { it.totalTimeInForeground } }
        .sortedByDescending { it.second }.take(6)
}

fun dur(ms: Long) = "${ms / 3600000}h ${ms / 60000 % 60}m"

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
fun Setup(usage: Boolean, onAgree: () -> Unit) {
    val c = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("🎩", fontSize = 56.sp)
        Text("Jadugar ka Jadoo", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Gold)
        Text("Tournament fair-play monitor", color = Color.White.copy(.7f))
        Card(colors = CardDefaults.cardColors(CardC), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This app records, during the tournament:", fontWeight = FontWeight.SemiBold, color = Gold)
                listOf("📦 Installed, new and removed apps", "▶️ Which app is open, and when", "⏱ Screen time per app", "🔌 USB devices, USB debugging, charging",
                    "🔁 Phone restarts and app stop/start gaps").forEach { Text(it, color = Color.White) }
                Text("It never reads messages, photos or browsing.", color = Color.White.copy(.6f), fontSize = 13.sp)
            }
        }
        OutlinedButton({ c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
            Text(if (usage) "✅ Usage access granted" else "1. Grant Usage Access", color = Gold)
        }
        Button(onAgree, Modifier.fillMaxWidth().height(52.dp), enabled = usage, shape = RoundedCornerShape(16.dp)) { Text("2. I agree – start monitoring", fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun Home() {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(containerColor = Color.Transparent, bottomBar = {
        NavigationBar(containerColor = CardC) {
            listOf("📊" to "Dashboard", "📜" to "Timeline").forEachIndexed { i, t ->
                NavigationBarItem(tab == i, { tab = i }, icon = { Text(t.first, fontSize = 20.sp) }, label = { Text(t.second) })
            }
        }
    }) { p -> Box(Modifier.padding(p)) { if (tab == 0) Dashboard() else Timeline() } }
}

@Composable
fun Stat(label: String, value: String, m: Modifier) {
    Card(m, colors = CardDefaults.cardColors(CardC), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Gold)
            Text(label, fontSize = 12.sp, color = Color.White.copy(.7f))
        }
    }
}

@Composable
fun Dashboard() {
    val c = LocalContext.current
    var logs by remember { mutableStateOf(Store.logs(c)) }
    var top by remember { mutableStateOf(emptyList<Pair<String, Long>>()) }
    var n by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { logs = Store.logs(c); top = topApps(c); n = Store.userApps(c).size; delay(5000) } }
    val max = (top.firstOrNull()?.second ?: 1L).toFloat()
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("🎩 Jadugar ka Jadoo", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Gold)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF14532D)).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF4ADE80))); Spacer(Modifier.width(8.dp))
                Text("Monitoring active", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Apps installed", n.toString(), Modifier.weight(1f))
                Stat("Screen time today", dur(top.sumOf { it.second }), Modifier.weight(1f))
                Stat("Events logged", logs.size.toString(), Modifier.weight(1f))
            }
        }
        item { Text("Most used today", fontWeight = FontWeight.SemiBold, color = Color.White) }
        items(top) { (name, ms) ->
            Card(colors = CardDefaults.cardColors(CardC), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row { Text(name, Modifier.weight(1f), color = Color.White); Text(dur(ms), color = Gold) }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { ms / max }, Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = Violet, trackColor = Color.White.copy(.1f))
                }
            }
        }
        if (top.isEmpty()) item { Text("No usage data yet.", color = Color.White.copy(.5f)) }
    }
}

fun colorFor(t: String) = when {
    listOf("REMOVED", "GAP", "USB", "REBOOT", "STOPPED", "DEBUG").any { t.contains(it) } -> Color(0xFFF87171)
    t.contains("INSTALLED") -> Color(0xFFFBBF24)
    t.startsWith("APP_OPENED") || t == "APP_STARTED" -> Color(0xFF4ADE80)
    else -> Violet
}

@Composable
fun Timeline() {
    val c = LocalContext.current
    var logs by remember { mutableStateOf(Store.logs(c)) }
    LaunchedEffect(Unit) { while (true) { logs = Store.logs(c); delay(3000) } }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("📜 Timeline", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Gold) }
        items(logs) { e ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardC).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colorFor(e.type))); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.type, fontWeight = FontWeight.SemiBold, color = Color.White, fontSize = 14.sp)
                    if (e.detail.isNotBlank()) Text(e.detail, color = Color.White.copy(.7f), fontSize = 13.sp)
                }
                Text(e.time, color = Color.White.copy(.5f), fontSize = 11.sp)
            }
        }
    }
}
