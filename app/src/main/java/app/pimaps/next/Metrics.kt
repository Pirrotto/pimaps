package app.pimaps.next

import android.annotation.SuppressLint
import android.location.GnssStatus
import android.location.LocationManager
import android.net.TrafficStats
import android.os.*
import app.pimaps.next.EventLog.Event
import kotlinx.coroutines.*

internal class Metrics(private val manager: LocationManager) {
    private var started = 0L
    private var previous = 0L
    private var lastReport = 0L
    private var sats = -1
    private var observing = false
    private var job: Job? = null
    @Volatile var fps = 0L
    private val callback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            sats = status.satelliteCount * 1000 + (0 until status.satelliteCount).count { status.usedInFix(it) }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(fine: Boolean) {
        if (job != null || !Diagnostics.enabled) return
        started = SystemClock.elapsedRealtime()
        previous = 0
        sats = -1
        if (fine) observing = runCatching {
            @Suppress("DEPRECATION")
            manager.registerGnssStatusCallback(callback,Handler(Looper.getMainLooper()))
        }.getOrDefault(false)
        job = CoroutineScope(Dispatchers.Main).launch {
            val uid = android.os.Process.myUid()
            val base = TrafficStats.getUidRxBytes(uid)
            while (isActive && Diagnostics.enabled) {
                if (sats >= 0) Diagnostics.event(Event.SATELLITES,sats.toLong())
                if (fps > 0) { Diagnostics.event(Event.FPS,fps); fps = 0 }
                val bytes = TrafficStats.getUidRxBytes(uid)
                if (base >= 0 && bytes >= base) Diagnostics.event(Event.NETWORK_KB,(bytes-base)/1024)
                val pss = withContext(Dispatchers.Default) { Debug.getPss() }
                Diagnostics.event(Event.PSS,pss/1024)
                delay(15000)
            }
        }
    }

    fun fix() {
        if (job == null || !Diagnostics.enabled) return
        val now = SystemClock.elapsedRealtime()
        if (previous == 0L) Diagnostics.event(Event.FIRST_FIX,now-started)
        else if (now-lastReport >= 10000) {
            Diagnostics.event(Event.GPS_INTERVAL,now-previous)
            lastReport = now
        }
        previous = now
    }

    fun stop() {
        job?.cancel()
        job = null
        if (observing) manager.unregisterGnssStatusCallback(callback)
        observing = false
    }
}
