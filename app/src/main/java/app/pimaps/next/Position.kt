package app.pimaps.next

import android.location.Location
import android.location.LocationManager
import android.os.SystemClock

internal fun Location.trusted(): Boolean = hasAccuracy() && reliableGps(
    provider == LocationManager.GPS_PROVIDER,accuracy,
    SystemClock.elapsedRealtime()-elapsedRealtimeNanos/1_000_000L
)

internal fun Location.velocity(): Double? = speed.toDouble().takeIf {
    hasSpeed() && it.isFinite() && it >= 0 && (!hasSpeedAccuracy() || speedAccuracyMetersPerSecond <= 3f)
}

internal fun Journey.receive(location: Location, voice: Speech) {
    if (guide == null || paused) return
    if (!location.trusted()) {
        // Act once, when a matched GPS becomes unusable. Later weak or network fixes change nothing:
        // they must not silence tunnel warnings or cancel a reroute already under way.
        if (update?.matched == true && estimate == null) {
            Diagnostics.event(EventLog.Event.GPS_WEAK)
            interruptFix()
            voice.stop()
        }
        return
    }
    voiceOwner = voice
    val old = update
    val line = locate(location.place(),location.accuracy,location.velocity(),location.elapsedRealtimeNanos/1_000_000L)
    if (old === update) return
    if (old?.matched != true && update?.matched == true) Diagnostics.event(EventLog.Event.GPS_READY)
    if (update?.matched != true) voice.stop()
    if (line != null && audible()) voice.say(line)
    else if (voiceMode == 1 && update?.reroute == true && busy) voice.say(phrase(R.string.voice_rerouting))
}

// Display only. Never use this provider in navigation or online requests.
internal fun Estimate.displayLocation() = Location("estimate").apply {
    latitude = point.lat
    longitude = point.lon
    bearing = this@displayLocation.bearing
    speed = velocity.toFloat()
    time = System.currentTimeMillis()
    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
}
