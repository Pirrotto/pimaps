package app.pimaps.next

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

// Shared navigation state for the phone, the background service and Android Auto. PiMapsApp keeps
// the only instance for the whole process, so it has its own scope (the same dispatcher and
// supervisor that viewModelScope used) and nothing tied to an Activity.
internal class Journey(app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val reviews = RoadReviewEngine()
    private val prefs = app.getSharedPreferences("places", 0)
    var vehicle by mutableIntStateOf(prefs.getInt("vehicle",0).coerceIn(0,6))
        private set
    var pickingVehicle by mutableStateOf(false)
    fun chooseVehicle(id: Int) {
        require(id in 0..6)
        vehicle = id
        prefs.edit { putInt("vehicle",id) }
    }
    var showPlaces by mutableStateOf(prefs.getBoolean("poi",true))
        private set
    var zoomButtons by mutableStateOf(prefs.getBoolean("zoomButtons",false))
        private set
    var buildings by mutableStateOf(prefs.getBoolean("buildings",true))
        private set
    var largeNames by mutableStateOf(prefs.getBoolean("largeNames",false))
        private set
    var trafficLink by mutableStateOf(prefs.getBoolean("trafficLink",true))
        private set
    fun places(value: Boolean) { showPlaces = value; prefs.edit { putBoolean("poi",value) } }
    fun zoomControls(value: Boolean) { zoomButtons = value; prefs.edit { putBoolean("zoomButtons",value) } }
    fun buildingsVisible(value: Boolean) { buildings = value; prefs.edit { putBoolean("buildings",value) } }
    fun largerNames(value: Boolean) { largeNames = value; prefs.edit { putBoolean("largeNames",value) } }
    fun externalTraffic(value: Boolean) { trafficLink = value; prefs.edit { putBoolean("trafficLink",value) } }
    var recent by mutableStateOf<List<Place>>(emptyList())
        private set
    fun clearRecent() { recent = emptyList() }

    var saved by mutableStateOf(readSaved())
        private set
    var destination by mutableStateOf<Place?>(null)
        private set
    var routes by mutableStateOf<List<Route>>(emptyList())
        private set
    var selected by mutableIntStateOf(0)
        private set
    val route get() = routes.getOrNull(selected)
    var guide by mutableStateOf<Guide?>(null)
        private set
    var update by mutableStateOf<Guide.Update?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var eco by mutableStateOf(prefs.getBoolean("eco",false))
        private set
    fun setEconomy(value: Boolean) {
        eco = value
        prefs.edit { putBoolean("eco",value) }
    }
    var paused by mutableStateOf(false)
        private set
    private var gate = ReplanGate()
    // Automatic reroute after a network failure: 5 s, 15 s, 30 s, then when the network returns.
    private val retry = Retry()
    private var retryJob: Job? = null
    private var waitingNetwork = false
    private var lastPlace: Place? = null
    private val main = Handler(Looper.getMainLooper())
    init {
        runCatching {
            app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { main.post { networkBack() } }
                })
        }
    }
    private fun networkBack() {
        if (!waitingNetwork) return
        waitingNetwork = false
        retry.reset()
        retryNow()
    }
    private fun stopRetries() {
        retryJob?.cancel()
        retryJob = null
        waitingNetwork = false
        retry.reset()
    }
    private fun scheduleRetry() {
        val expected = guide ?: return
        val wait = retry.next()
        if (wait == null) {
            waitingNetwork = true
            message = res(R.string.route_waiting_network)
            return
        }
        message = res(R.string.route_retry, wait/1000)
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(wait)
            if (guide === expected) retryNow()
        }
    }
    // Only while still off route, guiding and not already asking: from the latest GPS fix.
    private fun retryNow() {
        val current = guide ?: return
        if (!current.offRoad || current.arrived) { stopRetries(); return }
        val p = lastPlace ?: return
        if (paused || busy || !routingConsent) return
        request(p,automatic = true)
    }
    private var tunnel: Tunnel? = null
    private var ticker: Job? = null
    var estimate by mutableStateOf<Estimate?>(null)
        private set
    // The voice of the screen that receives the GPS (phone, car or background service). Tunnel
    // warnings go there, so the phone and the car never both speak.
    var voiceOwner: Speech? = null
    private var wheelTime = -1L
    private var wheel = 0.0
    fun carSpeed(value: Double?, time: Long) {
        if (value == null) { wheelTime = -1; return }
        if (value !in 0.0..65.0 || time <= wheelTime || SystemClock.elapsedRealtime()-time !in 0L..2500L) return
        if (wheelTime < 0) Diagnostics.event(EventLog.Event.CAR_SPEED_READY)
        wheelTime = time
        wheel = value
    }
    fun wheelSpeed(now: Long) = wheel.takeIf { wheelTime >= 0 && now-wheelTime in 0L..2500L }
    private fun endEstimate() {
        if (estimate != null) Diagnostics.event(EventLog.Event.ESTIMATE_END)
        estimate = null
    }
    private fun resetTrack() {
        ticker?.cancel()
        tunnel = null
        endEstimate()
    }
    private var lastFixTime = -1L
    fun pause() {
        val current = guide ?: return
        if (current.arrived || paused) return
        cancel()
        paused = true
        tunnel?.clear()
        endEstimate()
        interruptFix()
        Diagnostics.event(EventLog.Event.GUIDE_PAUSE)
    }
    fun resume() {
        if (!paused || guide == null) return
        paused = false
        Diagnostics.event(EventLog.Event.GUIDE_RESUME)
    }
    fun interruptFix() {
        val current = guide ?: return
        if (current.arrived) return
        current.interrupted()
        if (busy) cancel()
        update = update?.copy(matched=false,voice=null,reroute=false,offRoad=false)
    }

    var carActive by mutableStateOf(false)
    var voiceMode by mutableIntStateOf(prefs.getInt("audio",0))
        private set
    val speak get() = voiceMode == 0
    val audioLabel get() = res(listOf(R.string.audio_voice,R.string.audio_alerts,R.string.audio_silent)[voiceMode])
    fun cycleAudio() {
        selectAudio((voiceMode+1)%3)
    }
    fun selectAudio(value: Int) {
        require(value in 0..2)
        voiceMode = value
        prefs.edit { putInt("audio",voiceMode) }
    }
    fun audible() = speak || (voiceMode == 1 && update?.arrived == true)
    var suggest by mutableStateOf(prefs.getBoolean("suggest",false))
        private set
    fun allowSuggestions(on: Boolean) {
        suggest = on && searchConsent
        prefs.edit { putBoolean("suggest",suggest) }
    }
    var info by mutableStateOf(prefs.getBoolean("info",false))
        private set
    fun allowInfo(on: Boolean) {
        info = on
        prefs.edit { putBoolean("info",on) }
    }
    private val privacy = app.getSharedPreferences("privacy", 0)
    var routingConsent by mutableStateOf(privacy.getBoolean("routes",false))
        private set
    var searchConsent by mutableStateOf(privacy.getBoolean("search",false))
        private set
    var voiceConsent by mutableStateOf(privacy.getBoolean("voice",false))
        private set

    fun allowRoutes(value: Boolean) {
        routingConsent = value
        if (!value) cancel()
        privacy.edit { putBoolean("routes",value) }
    }
    fun allowSearch(value: Boolean) {
        searchConsent = value
        if (!value) allowSuggestions(false)
        privacy.edit { putBoolean("search",value) }
    }
    fun allowVoice(value: Boolean) {
        voiceConsent = value
        privacy.edit { putBoolean("voice",value) }
    }
    var previewOrigin: Place? = null
    private var job: Job? = null

    private fun readSaved(): Map<String,Place> = runCatching {
        val data = JSONObject(prefs.getString("saved","{}") ?: "{}")
        data.keys().asSequence().associateWith { key ->
            val a = data.getJSONArray(key)
            Place(a.getString(0), a.getDouble(1), a.getDouble(2),a.optString(3,""),a.optString(4,""))
        }
    }.getOrDefault(emptyMap())

    fun save(key: String, place: Place?) {
        saved = if (place == null) saved - key else saved + (key to place)
        val obj = JSONObject()
        saved.forEach { (k,p) -> obj.put(k, JSONArray().put(p.name).put(p.lat).put(p.lon).put(p.osm).put(p.kind)) }
        prefs.edit { putString("saved",obj.toString()) }
    }

    /** A place of Salvati becomes Casa or Lavoro. The previous one goes back to Salvati, nothing is lost. */
    fun assignRole(role: String, key: String, place: Place) {
        require(role == "Casa" || role == "Lavoro")
        saved[role]?.takeIf { it.coords() != place.coords() }?.let { old -> save("p:" + old.coords(), old) }
        if (key != role) save(key, null)
        save(role, place)
    }

    fun cancel() {
        job?.cancel()
        job = null
        busy = false
        message = ""
    }

    fun pick(p: Place?) {
        if (guide != null) Diagnostics.event(EventLog.Event.GUIDE_STOP)
        cancel()
        stopRetries()
        paused = false
        resetTrack()
        destination = p
        routes = emptyList()
        guide = null
        update = null
        previewOrigin = null
        selected = 0
    }

    fun select(index: Int) {
        if (guide == null && index in routes.indices) selected = index
    }

    fun start() {
        val selectedRoute = route ?: return
        if (busy || guide != null) return
        destination?.let { place ->
            recent = (listOf(place) + recent).distinctBy { it.coords() }.take(12)
        }
        gate = ReplanGate()
        begin(selectedRoute)
        Diagnostics.event(EventLog.Event.GUIDE_START)
    }

    private fun begin(chosen: Route) {
        stopRetries()
        paused = false
        lastFixTime = -1L
        resetTrack()
        guide = Guide(chosen,gate)
        tunnel = Tunnel(chosen)
        ticker = scope.launch {
            while (isActive && guide?.arrived == false) {
                delay(1000)
                if (paused || busy) continue
                val now = SystemClock.elapsedRealtime()
                val next = tunnel?.tick(now,wheelSpeed(now))
                if (next == null) { endEstimate(); continue }
                if (estimate == null) {
                    Diagnostics.event(EventLog.Event.ESTIMATE_START)
                    interruptFix()
                    voiceOwner?.stop()
                }
                estimate = next
                val line = guide?.estimate(next.meters,now,next.velocity)
                if (line != null && speak) voiceOwner?.say(line)
            }
        }
        update = null
        message = ""
    }

    fun request(origin: Place, via: Place? = null, automatic: Boolean = false) {
        val end = destination ?: return
        if (!routingConsent || busy) return
        val previous = guide
        if (paused || automatic != (previous != null)) return
        val oldProgress = previous?.progress ?: 0.0
        // An explicit stop replaces a pending stop only after confirmation and a successful response.
        val keep = via ?: if (automatic) previous?.pendingVia else null
        message = ""
        busy = true
        job = scope.launch {
            try {
                val began = SystemClock.elapsedRealtime()
                val candidates = withContext(Dispatchers.IO) {
                    val raw = Online.route(origin,end,keep) { isActive && routingConsent }
                    ensureActive()
                    reviews.compare(raw,System.currentTimeMillis())
                }
                Diagnostics.event(EventLog.Event.ROUTE_MS,SystemClock.elapsedRealtime()-began)
                Diagnostics.event(EventLog.Event.ROUTE_COUNT,candidates.size.toLong())
                ensureActive()
                val preferred = if (previous == null || candidates.size < 2) 0 else
                    withContext(Dispatchers.Default) { closestAlternative(previous.route,oldProgress,candidates) }
                ensureActive()
                if (automatic && (previous != guide || previous?.arrived == true || (via == null && previous?.offRoad != true))) return@launch
                if (candidates.isEmpty()) {
                    message = res(R.string.route_none)
                    return@launch
                }
                if (!automatic && via != null && routes.isNotEmpty()) {
                    val direct = routes.filter { it.via == null }.take(2)
                    routes = direct + candidates.first()
                    selected = routes.lastIndex
                } else {
                    previewOrigin = origin
                    routes = candidates
                    selected = preferred
                }
                if (automatic) begin(candidates[preferred])
                Diagnostics.event(EventLog.Event.ROUTE_READY)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Diagnostics.event(EventLog.Event.ROUTE_FAILED)
                Diagnostics.network()
                if (automatic && previous === guide && retryable(e)) scheduleRetry()
                else message = if (e is IllegalStateException) e.message.orEmpty() else res(R.string.route_failed)
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun locate(p: Place, accuracy: Float, speed: Double?, time: Long): String? {
        val current = guide ?: return null
        if (paused || current.arrived || time <= lastFixTime ||
            !reliableGps(true,accuracy,SystemClock.elapsedRealtime()-time)) return null
        val recovering = tunnel?.recovering == true
        if (tunnel?.accept(p,time,accuracy,speed,wheelSpeed(time)) == false) return null
        if (recovering) current.recovered()
        endEstimate()
        lastFixTime = time
        lastPlace = p
        val next = current.fix(p,time,accuracy,speed)
        update = next
        if (!next.offRoad) stopRetries()
        if (next.matched && !next.arrived) tunnel?.observe(current.progress,time,accuracy,speed,next.cue.meters)
        else tunnel?.clear()
        if (!next.offRoad && !busy) message = ""
        if (next.reroute && !busy && routingConsent) {
            Diagnostics.event(EventLog.Event.REROUTE)
            request(p,automatic = true)
        }
        if (next.arrived) Diagnostics.event(EventLog.Event.ARRIVAL)
        return next.voice
    }
}
