package com.jadugar.jadoo

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Uploader {
    private fun row(p: String, d: String, id: String, ts: Long, t: String, det: String) =
        JSONObject().put("player", p).put("device", d).put("device_id", id).put("ts", ts).put("type", t).put("detail", det)

    /** Asks the server if the organizer wants a fresh location reading. Returns the request id, or null. Never throws. */
    fun pollLocation(c: Context): Long? {
        if (Config.SUPABASE_URL.startsWith("PASTE")) return null
        return try {
            val id = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: return null
            val con = URL(Config.SUPABASE_URL.trimEnd('/') + "/rest/v1/rpc/poll_location_request").openConnection() as HttpURLConnection
            con.requestMethod = "POST"; con.connectTimeout = 8000; con.readTimeout = 8000; con.doOutput = true
            con.setRequestProperty("apikey", Config.SUPABASE_KEY)
            if (Config.SUPABASE_KEY.startsWith("eyJ")) con.setRequestProperty("Authorization", "Bearer " + Config.SUPABASE_KEY)
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(JSONObject().put("p_device_id", id).toString().toByteArray()) }
            val body = if (con.responseCode in 200..299) con.inputStream.bufferedReader().readText().trim() else ""
            con.disconnect()
            body.toDoubleOrNull()?.toLong()
        } catch (e: Exception) { null }
    }

    /** Upload right now in the background (used for call events). If offline, the normal 10 s retry picks it up. */
    fun now(c: Context) { Thread { run(c, false) }.start() }

    /** Sends new log lines (and optionally a heartbeat) to Supabase. Unsent lines are retried next time. */
    @Synchronized
    fun run(c: Context, beat: Boolean) {
        if (Config.SUPABASE_URL.startsWith("PASTE")) return
        val p = Store.p(c)
        val f = File(Store.dir(c), "log.txt")
        val all = if (f.exists()) f.readLines() else emptyList()
        val idx = p.getInt("upIdx", 0).coerceAtMost(all.size)
        val batch = all.drop(idx).take(200)
        val player = p.getString("player", "unknown") ?: "unknown"
        val id = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        val device = "${Build.MODEL} ($id)"
        val arr = JSONArray()
        batch.forEach {
            val s = it.split("|", limit = 3)
            if (s.size == 3) arr.put(row(player, device, id, s[0].toLongOrNull() ?: System.currentTimeMillis(), s[1], s[2]))
        }
        if (beat) {
            val b = (c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            arr.put(row(player, device, id, System.currentTimeMillis(), "HEARTBEAT", "battery $b%"))
        }
        if (arr.length() == 0) return
        try {
            val con = URL(Config.SUPABASE_URL.trimEnd('/') + "/rest/v1/logs").openConnection() as HttpURLConnection
            con.requestMethod = "POST"; con.connectTimeout = 8000; con.readTimeout = 8000; con.doOutput = true
            con.setRequestProperty("apikey", Config.SUPABASE_KEY)
            if (Config.SUPABASE_KEY.startsWith("eyJ")) con.setRequestProperty("Authorization", "Bearer " + Config.SUPABASE_KEY)
            con.setRequestProperty("Content-Type", "application/json"); con.setRequestProperty("Prefer", "return=minimal")
            con.outputStream.use { it.write(arr.toString().toByteArray()) }
            if (con.responseCode in 200..299) p.edit().putInt("upIdx", idx + batch.size).apply()
            con.disconnect()
        } catch (e: Exception) { /* offline: try again in 10 seconds */ }
    }
}
