package app.pimaps.next

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.*
import androidx.car.app.model.*
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.Speed
import androidx.core.content.ContextCompat
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.*
import androidx.car.app.validation.HostValidator
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.*
import kotlinx.coroutines.*
import org.maplibre.android.MapLibre
import java.util.TimeZone

class PiCarService : CarAppService() {
    override fun createHostValidator() = HostValidator.Builder(this)
        .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
    override fun onCreateSession() = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen {
            MapLibre.getInstance(applicationContext)
            val screen = DriveScreen(carContext,(application as PiMapsApp).journey)
            lifecycle.addObserver(screen)
            return screen
        }
    }
}

private class CarSearch(ctx: CarContext, val trip: Journey, val choose: (Place) -> Unit) :
    Screen(ctx), SearchTemplate.SearchCallback {
    private var query = ""
    private var job: Job? = null
    private var results = emptyList<Place>()
    private var status = "Cerca una destinazione"
    private fun search(text: String,auto: Boolean) {
        query = text.trim().take(160)
        job?.cancel()
        results = emptyList()
        status = if (!trip.searchConsent) "Attiva la ricerca sul telefono" else "Conferma per cercare"
        invalidate()
        if (!trip.searchConsent || query.length < 2 || (auto && (query.length < 3 || !trip.suggest))) return
        job = lifecycleScope.launch {
            status = "Ricerca…"
            try {
                results = trip.lookup(query,auto)
                status = "Nessun risultato"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "Servizio non disponibile" }
            invalidate()
        }
    }
    override fun onSearchTextChanged(searchText: String) = search(searchText,true)
    override fun onSearchSubmitted(searchText: String) = search(searchText,false)
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder().setNoItemsMessage(status)
        val local = trip.saved.filter { (k,p) -> "$k ${p.name}".matchesSearch(query) }
        val online = if (trip.searchConsent) results else emptyList()
        val options = local.map { (k,p) -> (if(k.startsWith("p:")) p.name else "$k · "+p.name) to p } +
            trip.recent.filter { it.name.matchesSearch(query) }.take(if (online.isEmpty()) 3 else 1).map { "Recente · " + it.name to it } +
            online.ranked(query,null).map { it.name to it }
        for ((label,p) in options.distinctBy { it.second.coords() }.take(6)) {
            list.addItem(Row.Builder().setTitle(label.substringBefore(","))
                .addText(label.substringAfter(", ","Luogo")).setOnClickListener {
                    job?.cancel()
                    screenManager.pop()
                    choose(p)
                }.build())
        }
        return SearchTemplate.Builder(this).setHeaderAction(Action.BACK)
            .setShowKeyboardByDefault(false).setSearchHint("Dove andiamo?").setItemList(list.build()).build()
    }
}

private class DriveScreen(ctx: CarContext, val trip: Journey) : Screen(ctx),
    DefaultLifecycleObserver, LocationListener, NavigationManagerCallback {
    private val manager = ctx.getSystemService(LocationManager::class.java)!!
    private val nav = ctx.getCarService(NavigationManager::class.java)
    private val maps = CarMap(ctx,trip)
    private val voice = Speech(ctx)
    private var fix: Location? = null
    private var carInfo: CarInfo? = null
    private val speeds = OnCarDataAvailableListener<Speed> { data ->
        if (carInfo != null) {
            val sample = listOf(data.rawSpeedMetersPerSecond,data.displaySpeedMetersPerSecond)
                .firstOrNull { it.status == CarValue.STATUS_SUCCESS && it.value != null }
            if (sample != null) trip.carSpeed(sample.value?.toDouble(),sample.timestampMillis)
        }
    }
    private fun displayed() = trip.estimate?.displayLocation() ?: gps()
    private var active = false
    private var registered = false
    private var listener: Job? = null
    private var previousGuide: Guide? = null
    private fun toast(msg: String) = CarToast.makeText(carContext,msg,CarToast.LENGTH_SHORT).show()
    private fun gps() = fix?.takeIf { it.trusted() }
    private fun previewFix() = fix?.takeIf { it.hasAccuracy() && it.accuracy <= 150 &&
        SystemClock.elapsedRealtime()-it.elapsedRealtimeNanos/1_000_000L in 0L until 12000L }
    @SuppressLint("MissingPermission")
    override fun onStart(owner: LifecycleOwner) {
        Diagnostics.event(EventLog.Event.CAR_START)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(maps)
        nav.setNavigationManagerCallback(this)
        if (carContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            registered = runCatching {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,this,Looper.getMainLooper())
            }.isSuccess
        }
        if (!registered) toast("Abilita il GPS preciso sul telefono")
        trip.carActive = false
        if (carContext.carAppApiLevel >= 3 && carContext.checkSelfPermission("com.google.android.gms.permission.CAR_SPEED") == PackageManager.PERMISSION_GRANTED) {
            carInfo = runCatching {
                carContext.getCarService(CarHardwareManager::class.java).carInfo.also {
                    it.addSpeedListener(ContextCompat.getMainExecutor(carContext),speeds)
                }
            }.getOrNull()
        }
        listener = owner.lifecycleScope.launch {
            launch {
                // The journey speaks tunnel warnings through the voice that receives the GPS.
                snapshotFlow { trip.estimate }.collect {
                    maps.update(displayed(),false)
                    invalidate()
                }
            }
            launch {
                snapshotFlow { listOf(trip.route,trip.guide,trip.destination,trip.message,trip.busy,trip.voiceMode,trip.paused) }.collect {
                    val driving = trip.guide != null && !trip.paused
                    if (driving != active) {
                        if (driving) nav.navigationStarted() else { nav.navigationEnded(); voice.stop() }
                        active = driving
                    }
                    if (trip.guide !== previousGuide) { previousGuide = trip.guide; voice.stop() }
                    if (!trip.speak || trip.paused) voice.stop()
                    if (trip.message.isNotBlank()) toast(trip.message)
                    maps.update(displayed(),false)
                    invalidate()
                }
            }
            while (isActive) {
                delay(3000)
                if (fix != null && previewFix() == null) {
                    if (trip.carActive) trip.interruptFix()
                    fix = null
                    trip.carActive = false
                    if (trip.estimate == null) voice.stop()
                    maps.update(trip.estimate?.displayLocation(),false)
                    invalidate()
                }
            }
        }
    }
    override fun onStop(owner: LifecycleOwner) {
        listener?.cancel()
        runCatching { carInfo?.removeSpeedListener(speeds) }
        carInfo = null
        trip.carSpeed(null,0)
        manager.removeUpdates(this)
        registered = false
        if (trip.carActive) trip.interruptFix()
        fix = null
        trip.carActive = false
        voice.stop()
        if (active) nav.navigationEnded()
        active = false
        nav.clearNavigationManagerCallback()
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        maps.close()
        Diagnostics.event(EventLog.Event.CAR_STOP)
    }
    override fun onDestroy(owner: LifecycleOwner) { voice.release() }
    override fun onStopNavigation() {
        active = false
        voice.stop()
        trip.pick(null)
    }
    override fun onLocationChanged(location: Location) {
        if (!registered) return
        if ((fix?.elapsedRealtimeNanos ?: -1L) >= location.elapsedRealtimeNanos) return
        fix = location
        val loc = gps()
        if (trip.carActive || loc != null) trip.receive(location,voice)
        trip.carActive = loc != null
        maps.update(displayed(),false)
        invalidate()
    }
    @Deprecated("Android 8") override fun onStatusChanged(provider: String?,status: Int,extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) { fix = null; trip.carActive = false; voice.stop(); maps.update(trip.estimate?.displayLocation(),false); invalidate() }
    private fun calculate() {
        val origin = previewFix()?.place()
        when {
            !trip.routingConsent -> toast("Attiva i percorsi sul telefono")
            origin == null -> toast("Posizione assente. Controlla il GPS sul telefono")
            else -> trip.request(origin,trip.route?.via)
        }
    }
    // One lane image per cue: onGetTemplate runs often and the picture does not change.
    private var lanesCache: Pair<Cue,CarIcon>? = null
    private fun lanesIcon(cue: Cue): CarIcon? {
        lanesCache?.let { (c,icon) -> if (c == cue) return icon }
        val icon = runCatching {
            CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithBitmap(cue.lanesBitmap())).build()
        }.getOrNull() ?: return null
        lanesCache = cue to icon
        return icon
    }
    private fun distance(m: Double) = if (m >= 1000) Distance.create(m/1000,Distance.UNIT_KILOMETERS_P1)
        else Distance.create(m.coerceAtLeast(0.0),Distance.UNIT_METERS)
    override fun onGetTemplate(): Template {
        val template = NavigationTemplate.Builder()
        val strip = ActionStrip.Builder()
        fun button(name: String, click: () -> Unit) {
            val icon = when (name) {
                "Pausa" -> R.drawable.car_pause
                "Riprendi" -> R.drawable.car_resume
                "Fine" -> R.drawable.car_close
                "Silenzioso" -> R.drawable.car_muted
                "Voce attiva" -> R.drawable.car_sound
                "Solo avvisi" -> R.drawable.car_alerts
                "Segui" -> R.drawable.car_follow
                "Percorso" -> R.drawable.car_route
                else -> null
            }
            val action = Action.Builder().setOnClickListener { click() }
            if (icon == null) action.setTitle(name)
            else action.setIcon(CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithResource(carContext,icon)).build())
            strip.addAction(action.build())
        }
        val route = trip.route
        val target = trip.destination
        val update = trip.update
        val driving = trip.guide != null
        if (!driving) button("Cerca") {
            screenManager.push(CarSearch(carContext,trip) { p -> trip.pick(p); calculate() })
        }
        if (route != null && target != null) {
            val seconds = (update?.seconds ?: route.seconds).toLong().coerceAtLeast(0L)
            val eta = DateTimeWithZone.create(System.currentTimeMillis()+seconds*1000,TimeZone.getDefault())
            val estimate = TravelEstimate.Builder(distance(update?.remaining ?: route.meters),eta)
                .setRemainingTimeSeconds(seconds).build()
            if (driving) {
                val cue = update?.cue ?: route.cues.first()
                val message = when {
                    update?.arrived == true -> "Sei arrivato"
                    trip.paused -> "In pausa"
                    trip.estimate != null -> "Posizione stimata · GPS assente"
                    gps() == null || update == null -> "In attesa del GPS"
                    trip.busy -> "Ricalcolo…"
                    !update.matched && !update.offRoad -> "Verifica posizione"
                    update?.offRoad == true -> "Fuori percorso"
                    else -> null
                }
                val step = if (message == null) cue.carStep(update?.distance ?: cue.meters,::lanesIcon) else Step.Builder(message).build()
                val meters = if (message == null) update?.distance ?: cue.meters else 0.0
                val info = RoutingInfo.Builder().setCurrentStep(step,distance(meters))
                if (message == null && meters <= 600) {
                    update?.following?.takeIf { it.meters-cue.meters in 5.0..350.0 }?.let { info.setNextStep(it.carStep()) }
                }
                template.setNavigationInfo(info.build())
                if (active && !trip.paused) nav.updateTrip(Trip.Builder().addDestination(Destination.Builder().setName(target.name).build(),estimate).build())
                if (update?.arrived != true) button(if (trip.paused) "Riprendi" else "Pausa") {
                    if (trip.paused) trip.resume() else trip.pause()
                }
                button(trip.audioLabel) { trip.cycleAudio(); voice.stop(); toast(trip.audioLabel) }
                button(if (maps.overviewMode) "Segui" else "Percorso") {
                    maps.overviewMode = !maps.overviewMode
                    maps.update(displayed(),true)
                    invalidate()
                }
            } else {
                button("Avvia") {
                    if (!trip.busy && trip.route === route && trip.guide == null) {
                        trip.start()
                        invalidate()
                    }
                }
                if (trip.routes.size > 1) button("Alternativa") {
                    if (trip.routes.isNotEmpty()) {
                        trip.select((trip.selected+1)%trip.routes.size)
                        trip.route?.let { toast("${routeTitle(trip.routes,trip.selected)} · ${durationLabel(it.seconds)} · ${distanceLabel(it.meters)}") }
                    }
                }
            }
            template.setDestinationTravelEstimate(estimate)
        } else if (target != null) button(if (trip.busy) "Calcolo…" else "Calcola") { calculate() }
        if (target != null) button(if (driving) "Fine" else "Annulla") { trip.pick(null) }
        return template.setActionStrip(strip.build()).build()
    }
}
internal fun Location.place() = Place("Posizione",latitude,longitude)

// Lanes are drawn, never written: within 600 m of the maneuver the host shows the lane image.
private fun Cue.carStep(distance: Double = Double.MAX_VALUE, lanesImage: (Cue) -> CarIcon? = { null }): Step {
    val step = Step.Builder(text).setManeuver(carManeuver())
    if (distance <= 600 && lanes.any { it.valid }) {
        val image = lanesImage(this)
        if (image != null) {
            for (lane in carLanes()) step.addLane(lane)
            step.setLanesImage(image)
        }
    }
    return step.build()
}
