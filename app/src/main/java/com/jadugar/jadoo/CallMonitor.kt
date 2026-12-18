package com.jadugar.jadoo

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.TelephonyManager

/** Turns phone-state broadcasts into CALL_* events and uploads each one immediately. */
class CallMonitor(private val c: Context) : BroadcastReceiver() {
    private val h = Handler(Looper.getMainLooper())
    private var last = TelephonyManager.EXTRA_STATE_IDLE
    private var incoming = false; private var answered = false; private var ringLogged = false
    private var number: String? = null; private var startT = 0L; private var connectT = 0L

    /** Saved contact name (needs the contacts permission), e.g. "Ramesh". */
    @SuppressLint("MissingPermission")
    private fun nameOf(n: String): String? {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            c.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(n)), arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) { null }
    }
    private fun who(n: String?, cached: String? = null): String {
        val num = n.orEmpty(); if (num.isBlank()) return "unknown number"
        val name = nameOf(num) ?: cached?.takeIf { it.isNotBlank() }
        return if (name != null) "$name ($num)" else num
    }
    private fun log(type: String, d: String) { Store.log(c, type, d); Uploader.now(c) }
    private fun flushRing() { if (incoming && !ringLogged) { ringLogged = true; log("CALL_RINGING", "Incoming call from ${who(number)}") } }
    private val ringRun = Runnable { flushRing() }

    @Suppress("DEPRECATION")
    override fun onReceive(ctx: Context, i: Intent) {
        val st = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        if (st == last && num == null) return
        when (st) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (last != st) { incoming = true; answered = false; ringLogged = false; number = null; startT = System.currentTimeMillis(); h.postDelayed(ringRun, 1200) }
                if (num != null) number = num
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                if (last == st) return
                h.removeCallbacks(ringRun); connectT = System.currentTimeMillis()
                if (incoming) { flushRing(); answered = true; log("CALL_ANSWERED", "Answered call from ${who(number)}") }
                else { startT = connectT; log("CALL_OUTGOING", "Outgoing call started (the number is added when the call ends)") }
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                if (last == st) return
                h.removeCallbacks(ringRun)
                val wasIn = incoming; val wasAns = answered; val n0 = number; val t0 = startT
                val d0 = if (connectT > 0) (System.currentTimeMillis() - connectT) / 1000 else 0L
                if (wasIn && !wasAns) flushRing()
                incoming = false; answered = false; ringLogged = false; number = null; connectT = 0L
                h.postDelayed({ finish(wasIn, wasAns, n0, t0, d0) }, 2000)
            }
        }
        last = st
    }

    /** The call log is only reliable a moment after the call ends, so the number and duration are read now. */
    @SuppressLint("MissingPermission")
    private fun finish(wasIn: Boolean, wasAns: Boolean, n0: String?, t0: Long, d0: Long) {
        var num = n0 ?: ""; var dur = d0; var type = if (wasIn) 1 else 2; var cached: String? = null
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            try {
                c.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.CACHED_NAME),
                    "${CallLog.Calls.DATE} >= ?", arrayOf((t0 - 5000).toString()), "${CallLog.Calls.DATE} DESC")?.use {
                    if (it.moveToFirst()) { num = it.getString(0) ?: num; type = it.getInt(1); dur = it.getLong(2); cached = it.getString(3) }
                }
            } catch (e: Exception) { }
        }
        val w = who(num, cached)
        when {
            wasIn && !wasAns -> log("CALL_MISSED", (if (type == CallLog.Calls.REJECTED_TYPE) "Rejected" else "Missed") + " call from $w")
            wasIn -> log("CALL_ENDED", "Incoming call with $w lasted $dur s")
            else -> log("CALL_ENDED", "Outgoing call to $w lasted $dur s")
        }
    }
}
