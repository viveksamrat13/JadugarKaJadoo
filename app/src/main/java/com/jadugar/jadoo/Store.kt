package com.jadugar.jadoo

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

data class Entry(val time: String, val type: String, val detail: String, val ts: Long = 0L)

object Store {
    private val fmt = SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault())
    fun p(c: Context): SharedPreferences = c.getSharedPreferences("j", 0)
    fun dir(c: Context): File = c.getExternalFilesDir(null) ?: c.filesDir
    fun path(c: Context): String = File(dir(c), "log.txt").absolutePath

    @Synchronized
    fun log(c: Context, type: String, d: String = "", t: Long = System.currentTimeMillis()) {
        File(dir(c), "log.txt").appendText("$t|$type|${d.replace("\n", " ")}\n")
    }

    /** All saved events, newest first. The log file is append-only and never trimmed. */
    fun logs(c: Context): List<Entry> {
        val f = File(dir(c), "log.txt")
        if (!f.exists()) return emptyList()
        return f.readLines().asReversed().mapNotNull {
            val s = it.split("|", limit = 3); val t = s.getOrNull(0)?.toLongOrNull()
            if (s.size == 3 && t != null) Entry(fmt.format(Date(t)), s[1], s[2], t) else null
        }
    }

    /** Short ID shown to the player and stored on the server. Same after uninstall/reinstall while the app is signed with the same key (it is derived from ANDROID_ID). */
    fun deviceCode(c: Context): String {
        val id = android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: "unknown"
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(("jjv1:" + id).toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }
        return "JJ-${h.substring(0, 4)}-${h.substring(4, 8)}-${h.substring(8, 12)}"
    }

    fun label(c: Context, pkg: String): String = try {
        c.packageManager.getApplicationInfo(pkg, 0).loadLabel(c.packageManager).toString()
    } catch (e: Exception) { pkg }

    fun userApps(c: Context): Map<String, String> {
        val pm = c.packageManager
        return pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .associate { it.packageName to it.loadLabel(pm).toString() }
    }

    /** Compares installed apps with last snapshot; logs installs and removals. */
    fun scan(c: Context) {
        val now = userApps(c)
        val saved = p(c).getStringSet("snap", null)
        if (saved == null) log(c, "SNAPSHOT", "${now.size} apps installed at start")
        else {
            val old = saved.associate { it.substringBefore("\t") to it.substringAfter("\t") }
            (old.keys - now.keys).forEach { log(c, "APP_REMOVED", old[it] ?: it) }
            (now.keys - old.keys).forEach { log(c, "APP_INSTALLED", now[it] ?: it) }
        }
        p(c).edit().putStringSet("snap", now.map { "${it.key}\t${it.value}" }.toSet()).apply()
    }
}
