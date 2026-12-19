package com.jadugar.jadoo

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper

/**
 * One-shot location reads. Nothing keeps running afterwards, so Android's location
 * indicator is on only while a read is in progress. Call from the main thread.
 */
object LocationHelper {
    private val main = Handler(Looper.getMainLooper())

    /**
     * Tries each (provider, timeout in ms) in order. done(location, isCached) is called exactly once.
     * If no fresh fix arrives and allowCached is true, the newest last-known location is used (isCached = true).
     */
    @SuppressLint("MissingPermission")
    fun oneShot(c: Context, order: List<Pair<String, Long>>, allowCached: Boolean, done: (Location?, Boolean) -> Unit) {
        val lm = c.getSystemService(LocationManager::class.java)
        fun cachedFix(): Location? = if (!allowCached) null else try {
            order.mapNotNull { lm.getLastKnownLocation(it.first) }.maxByOrNull { it.time }
        } catch (e: Exception) { null }

        fun step(i: Int) {
            if (i >= order.size) { val l = cachedFix(); done(l, l != null); return }
            val provider = order[i].first; val timeout = order[i].second
            val enabled = try { lm.isProviderEnabled(provider) } catch (e: Exception) { false }
            if (!enabled) { step(i + 1); return }
            var over = false
            val cs = CancellationSignal()
            var timeoutRun: Runnable? = null
            var listener: LocationListener? = null
            fun finish(l: Location?) {
                if (over) return
                over = true
                timeoutRun?.let { main.removeCallbacks(it) }
                try { cs.cancel() } catch (e: Exception) { }
                listener?.let { try { lm.removeUpdates(it) } catch (e: Exception) { } }
                if (l != null) done(l, false) else step(i + 1)
            }
            val tr = Runnable { finish(null) }
            timeoutRun = tr
            main.postDelayed(tr, timeout)
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    lm.getCurrentLocation(provider, cs, c.mainExecutor) { finish(it) }
                } else {
                    val l2 = object : LocationListener {
                        override fun onLocationChanged(l: Location) { finish(l) }
                        @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                        override fun onProviderEnabled(p: String) {}
                        override fun onProviderDisabled(p: String) {}
                    }
                    listener = l2
                    lm.requestSingleUpdate(provider, l2, Looper.getMainLooper())
                }
            } catch (e: Exception) { finish(null) }
        }
        step(0)
    }
}
