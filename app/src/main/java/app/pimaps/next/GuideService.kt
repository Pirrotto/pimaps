package app.pimaps.next

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.location.*
import android.os.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** Foreground service started only from a visible phone session. All transitions run on main. */
class GuideService : Service(), LocationListener {
    companion object {
        internal var permissionRevision by mutableIntStateOf(0)
        internal var visible by mutableStateOf(false)
        internal var running by mutableStateOf(false)
        internal var failed by mutableStateOf(false)
        internal const val CHANNEL = "navigation"
    }
    private val trip get() = (application as PiMapsApp).journey
    private val manager by lazy { getSystemService(LocationManager::class.java) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine = lazy { Speech(this) }
    private val voice by engine
    private var previousNotice: Boolean? = null
    private var watching = false
    private var timeout: Job? = null
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL,"Navigazione",NotificationManager.IMPORTANCE_LOW))
            startForeground(60,notification(notice()))
        } catch (_: RuntimeException) {
            unavailable()
            return
        }
        running = true
        failed = false
        scope.launch {
            snapshotFlow { permissionRevision to notice() }.collect { (_,state) ->
                val manager = getSystemService(NotificationManager::class.java)
                val allowed = canNotify() && manager.areNotificationsEnabled() &&
                    manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
                if (allowed != previousNotice) {
                    previousNotice = allowed
                    Diagnostics.event(if (allowed) EventLog.Event.NOTICE_SENT else EventLog.Event.NOTICE_BLOCKED)
                }
                if (trip.guide != null && allowed) {
                    try {
                        getSystemService(NotificationManager::class.java).notify(60,notification(state))
                    } catch (_: SecurityException) { /* User revoked permission. */ }
                }
            }
        }
        scope.launch {
            snapshotFlow { trip.estimate != null }.collect { if (it && engine.isInitialized()) voice.stop() }
        }
        scope.launch {
            snapshotFlow { Triple(trip.guide != null,trip.update?.arrived == true,
                !visible && !trip.carActive && !trip.paused) }.collect { (active,arrived,background) ->
                if (!active || arrived) {
                    detach()
                    if (arrived && background) delay(4000)
                    if (trip.guide == null || trip.update?.arrived == true) stopSelf()
                } else if (background) attach() else {
                    detach()
                    if (engine.isInitialized()) voice.stop()
                }
            }
        }
    }
    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private data class Notice(val title: String,val detail: String,val paused: Boolean,val audio: Int)
    private fun notice(): Notice {
        val u = trip.update
        val title = when {
            trip.paused -> "Guida in pausa"
            u?.arrived == true -> "Sei arrivato"
            trip.estimate != null -> "GPS assente · Posizione stimata"
            trip.busy -> "Ricalcolo in corso"
            u?.offRoad == true -> "Fuori percorso"
            u?.matched != true -> "Guida attiva · Attendo il GPS"
            else -> "${u.cue.symbol}  ${distanceLabel(u.distance)} · ${u.cue.text}"
        }
        val sec = u?.seconds ?: trip.route?.seconds
        val meters = u?.remaining ?: trip.route?.meters
        val detail = if (sec == null || meters == null || trip.paused || u?.matched != true) "Tocca per tornare al percorso"
            else "Arrivo ${eta(sec)} · ${durationLabel(sec)} · ${distanceLabel(meters)}"
        return Notice(title,detail,trip.paused,trip.voiceMode)
    }

    private fun notification(state: Notice): Notification {
        val open = PendingIntent.getActivity(this,0, Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        fun base() = Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_vehicle)
            .setCategory(if (Build.VERSION.SDK_INT >= 28) Notification.CATEGORY_NAVIGATION else Notification.CATEGORY_SERVICE).setOnlyAlertOnce(true).setShowWhen(false)
            .setOngoing(true).setContentIntent(open).apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
        fun action(id: String, text: String) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this,R.drawable.ic_vehicle),text,
            PendingIntent.getService(this,0,Intent(this,GuideService::class.java).setAction(id),
                PendingIntent.FLAG_IMMUTABLE)).apply {
                    if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
                }.build()
        val public = base().setContentTitle(if (state.paused) "PiMaps · Guida in pausa" else "PiMaps · Guida attiva")
            .setContentText("Sblocca per vedere il percorso").build()
        return base().setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setContentTitle(state.title).setContentText(state.detail)
            .setStyle(Notification.BigTextStyle().bigText(state.detail))
            .addAction(action("audio",listOf("Voce","Avvisi","Muto")[state.audio]))
            .addAction(if (state.paused) action("resume","Riprendi") else action("pause","Pausa"))
            .addAction(action("end","Termina")).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (trip.guide == null) stopSelf()
        else when (intent?.action) {
            "audio" -> { trip.cycleAudio(); if (engine.isInitialized()) voice.stop() }
            "pause" -> trip.pause()
            "resume" -> trip.resume()
            "end" -> trip.pick(null)
        }
        return START_NOT_STICKY
    }

    private fun unavailable() {
        failed = true
        Diagnostics.event(EventLog.Event.BACKGROUND_UNAVAILABLE)
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun attach() {
        if (watching) return
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,this,mainLooper)
            watching = true
            Diagnostics.event(EventLog.Event.BACKGROUND_GUIDE)
            expiry(12000)
        } catch (_: RuntimeException) { unavailable() }
    }

    private fun expiry(ms: Long) {
        timeout?.cancel()
        timeout = scope.launch {
            delay(ms)
            if (watching && !visible && !trip.carActive) {
                trip.interruptFix()
                voice.stop()
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!watching || visible || trip.carActive || trip.paused || trip.update?.arrived == true) return
        val age = SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000L
        if (age !in 0L until 10000L) return
        trip.receive(location,voice)
        expiry(12000 - age)
    }
    override fun onProviderDisabled(provider: String) { expiry(0) }
    override fun onProviderEnabled(provider: String) {}
    @Deprecated("Legacy GPS callback")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private fun detach() {
        timeout?.cancel()
        if (watching) manager.removeUpdates(this)
        watching = false
    }
    override fun onDestroy() {
        scope.cancel()
        detach()
        if (engine.isInitialized()) voice.release()
        running = false
        super.onDestroy()
    }
}
