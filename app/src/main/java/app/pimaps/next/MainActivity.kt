package app.pimaps.next

import app.pimaps.next.EventLog.Event
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.annotation.SuppressLint
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.camera.CameraPosition
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.edit
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.math.roundToInt

enum class ThemeChoice(val label: String) { SYSTEM("Automatico"), LIGHT("Giorno"), DARK("Notte") }
enum class Loading { WAIT, READY, FAILED }

class MainActivity : ComponentActivity(), LocationListener {
    private lateinit var view: MapView
    private var map: MapLibreMap? = null
    private val manager by lazy { getSystemService(LocationManager::class.java)!! }
    private val trip get() = (application as PiMapsApp).journey
    private val metrics by lazy { Metrics(manager) }
    private val speech by lazy { Speech(this) }
    private var via by mutableStateOf<Place?>(null)
    private var startedScreen by mutableStateOf(false)
    private val prefs by lazy { getSharedPreferences("display", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var theme by mutableStateOf(ThemeChoice.SYSTEM)
    private var loading by mutableStateOf(Loading.WAIT)
    private var status by mutableStateOf(res(R.string.status_tap_gps))
    private var scaleMeters by mutableStateOf(0.0)
    private var speed by mutableStateOf<Int?>(null)
    private var reducePrefetch by mutableStateOf(false)
    private val layers = MapLayers(::loadStyle) {
        map?.cameraPosition?.let { camera ->
            camera.target?.let { center ->
                String.format(java.util.Locale.US,"https://www.google.com/maps/@?api=1&map_action=map&center=%.2f%%2C%.2f&zoom=%d&layer=traffic",
                    center.latitude,center.longitude,camera.zoom.roundToInt().coerceIn(3,19))
            }
        }
    }
    private val displayFix = DisplayFix()
    private var following by mutableStateOf(true)
    private var lastFix by mutableStateOf<Location?>(null)
    private var explainLocation by mutableStateOf(false)
    private var started = false
    private var watching = false
    private var firstZoom = true
    private var styleId = 0
    private var loadStart = 0L
    private var lastSample = -10000L
    private var recordedMap = false
    private fun timed(event: Event) {
        Diagnostics.event(event, SystemClock.elapsedRealtime() - loadStart)
    }

    private val stale = Runnable {
        Diagnostics.event(Event.LOST_FIX)
        speed = null
        // In a tunnel the journey keeps announcing from the estimate: do not cut it.
        if (trip.estimate == null) speech.stop()
        displayFix.reset()
        lastFix = null
        if (!trip.carActive) trip.interruptFix()
        status = res(R.string.status_gps_lost)
        if (trip.estimate == null) hidePosition()
    }
    private val timeout = Runnable {
        if (loading == Loading.WAIT) {
            timed(Event.MAP_TIMEOUT)
            Diagnostics.network()
            loading = Loading.FAILED
        }
    }

    private fun precise() = checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED
    private fun allowed() = precise() || checkSelfPermission(ACCESS_COARSE_LOCATION) == PERMISSION_GRANTED

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        GuideService.permissionRevision++
        if (!granted) Toast.makeText(this,res(R.string.toast_notifications_off),Toast.LENGTH_LONG).show()
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (allowed()) startTracking() else {
            Diagnostics.event(Event.LOCATION_DENIED)
            status = res(R.string.status_not_allowed)
            Toast.makeText(this, res(R.string.toast_location_settings), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        theme = ThemeChoice.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: ThemeChoice.SYSTEM
        following = savedInstanceState?.getBoolean("follow", true) ?: true
        firstZoom = savedInstanceState == null
        view = MapView(this)
        view.onCreate(savedInstanceState)
        view.addOnDidFinishLoadingMapListener {
            if (loadStart > 0 && !recordedMap) {
                recordedMap = true
                timed(Event.MAP_READY)
            }
        }
        view.addOnDidFailLoadingMapListener {
            timed(Event.MAP_FAILED)
            Diagnostics.network()
            if (loading == Loading.WAIT) loading = Loading.FAILED
        }
        view.getMapAsync { controller ->
            map = controller
            controller.setPrefetchZoomDelta(if (trip.eco || reducePrefetch) 0 else 1)
            controller.addOnMapClickListener { pos ->
                if (trip.busy || loading != Loading.READY) return@addOnMapClickListener false
                if (trip.route != null && trip.guide == null) {
                    val pixel = controller.projection.toScreenLocation(pos)
                    val radius = resources.displayMetrics.density * 10
                    val box = android.graphics.RectF(pixel.x-radius,pixel.y-radius,pixel.x+radius,pixel.y+radius)
                    for (prefix in listOf("time-","pi-route-")) {
                        val hits = trip.routes.indices.filter { it != trip.selected &&
                            controller.queryRenderedFeatures(box,"$prefix$it").isNotEmpty() }
                        if (hits.size == 1) {
                            trip.select(hits.first())
                            return@addOnMapClickListener true
                        }
                    }
                }
                if (trip.destination != null) return@addOnMapClickListener false
                val marker = controller.queryRenderedFeatures(controller.projection.toScreenLocation(pos),RESULTS).firstOrNull()
                val location = marker?.geometry() as? org.maplibre.geojson.Point
                if (marker != null && location != null) {
                    trip.pick(Place(marker.getStringProperty("name"),location.latitude(),location.longitude()))
                    return@addOnMapClickListener true
                }
                val ids = controller.style?.layers.orEmpty().filterIsInstance<org.maplibre.android.style.layers.SymbolLayer>()
                    .filter { it.sourceLayer == "poi" }.map { it.id }.toTypedArray()
                if (ids.isEmpty()) return@addOnMapClickListener false
                val hit = controller.queryRenderedFeatures(controller.projection.toScreenLocation(pos),*ids)
                    .firstOrNull { it.hasProperty("name") && it.geometry() is org.maplibre.geojson.Point }
                    ?: return@addOnMapClickListener false
                val xy = hit.geometry() as org.maplibre.geojson.Point
                val name = hit.getStringProperty("name")
                if (name.isNullOrBlank()) return@addOnMapClickListener false
                trip.pick(Place(name,xy.latitude(),xy.longitude(),kind = res(R.string.kind_map)))
                true
            }
            controller.addOnMapLongClickListener { point ->
                if (trip.guide == null && !trip.busy) {
                    val p = Place(res(R.string.place_point),point.latitude,point.longitude)
                    if (trip.route != null) via = p else trip.pick(p)
                }
                true
            }
            controller.uiSettings.apply {
                setLogoEnabled(false)
                setAttributionEnabled(false)
                setCompassFadeFacingNorth(true)
                val dp = resources.displayMetrics.density
                setCompassGravity(android.view.Gravity.TOP or android.view.Gravity.START)
                setCompassMargins((16 * dp).toInt(), (138 * dp).toInt(), 0, 0)
            }
            if (savedInstanceState == null) {
                controller.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(45.82, 9.08), 8.3))
            }
            fun updateScale() {
                if (trip.destination != null || view.width <= 0 || view.height <= 0) return
                val dp = resources.displayMetrics.density
                val y = view.height - 52 * dp
                fun at(x: Float) = controller.projection.fromScreenLocation(android.graphics.PointF(x*dp,y))
                scaleMeters = at(16f).distanceTo(at(116f))
            }
            controller.addOnCameraIdleListener { updateScale() }
            view.post { if (!isDestroyed) updateScale() }
            controller.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) following = false
            }
            loadStyle()
        }
        setContent {
            val fix = lastFix
            val point = fix?.let { Place(res(R.string.place_mine),it.latitude,it.longitude) }
            val guidanceHint = when {
                !allowed() -> res(R.string.hint_allow_location)
                !precise() -> res(R.string.hint_allow_precise)
                trip.guide != null && !manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> res(R.string.hint_enable_gps)
                fix != null -> res(R.string.status_approximate)
                else -> res(R.string.hint_searching_gps)
            }
            val gpsOk = trip.estimate == null && (trip.carActive || fix?.trusted() == true)
            LaunchedEffect(trip.estimate,loading,startedScreen) {
                // The journey silences the old phrase when the estimate starts, then may announce.
                if (trip.estimate != null) {
                    trip.estimate?.let { showPosition(it.displayLocation()) }
                } else if (fix == null) hidePosition()
            }
            val guiding = trip.guide != null && !trip.paused && trip.update?.arrived != true
            LaunchedEffect(guiding,startedScreen,precise()) {
                if (guiding && startedScreen && precise()) {
                    try {
                        startForegroundService(android.content.Intent(this@MainActivity,GuideService::class.java))
                        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PERMISSION_GRANTED &&
                            !prefs.getBoolean("notificationAsked",false)) {
                            prefs.edit { putBoolean("notificationAsked",true) }
                            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } catch (_: RuntimeException) {
                        GuideService.failed = true
                        Diagnostics.event(Event.BACKGROUND_UNAVAILABLE)
                    }
                }
            }
            LaunchedEffect(trip.showPlaces,loading) {
                if (loading == Loading.READY) map?.style?.showPlaces(trip.showPlaces)
            }
            LaunchedEffect(loading,layers.cycle,layers.transit,layers.blocks) {
                if (loading == Loading.READY) map?.style?.apply {
                    overlay("pi-cycle",this@MainActivity.layers.cycle)
                    overlay("pi-transit",this@MainActivity.layers.transit)
                    overlay("pi-extrusion",this@MainActivity.layers.blocks)
                }
            }
            LaunchedEffect(trip.largeNames,trip.buildings,loading) {
                if (loading == Loading.READY) map?.style?.applyPreferences(trip.largeNames,trip.buildings)
            }
            LaunchedEffect(trip.vehicle,loading) {
                val component = map?.locationComponent
                if (loading == Loading.READY && component?.isLocationComponentActivated == true) {
                    component.applyStyle(vehicleStyle())
                    lastFix?.let(::showPosition)
                }
            }
            LaunchedEffect(trip.eco,loading,reducePrefetch) {
                view.setMaximumFps(if (trip.eco) 30 else 60)
                map?.setPrefetchZoomDelta(if (trip.eco || reducePrefetch) 0 else 1)
            }
            LaunchedEffect(startedScreen, Diagnostics.enabled, precise(), map) {
                if (startedScreen && Diagnostics.enabled) {
                    metrics.start(precise())
                    map?.setOnFpsChangedListener { metrics.fps = it.toLong() }
                } else {
                    metrics.stop()
                    map?.setOnFpsChangedListener(null)
                }
            }
            LaunchedEffect(trip.destination, trip.route, trip.guide, loading) {
                val controller = map ?: return@LaunchedEffect
                if (loading != Loading.READY) return@LaunchedEffect
                controller.uiSettings.isCompassEnabled = trip.guide == null
                if (trip.guide == null && (controller.cameraPosition.tilt > 0 || controller.cameraPosition.padding?.any { it != 0.0 } == true)) {
                    controller.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(controller.cameraPosition)
                        .tilt(0.0).bearing(0.0).padding(0.0,0.0,0.0,0.0).build()))
                }
                controller.style?.display(trip.destination,trip.routes,trip.selected,trip.guide != null,dark())
                val route = trip.route
                val target = trip.destination
                when {
                    trip.guide != null -> {
                        following = true
                        firstZoom = true
                        fix?.let(::showPosition)
                    }
                    route != null -> {
                        following = false
                        val bounds = LatLngBounds.Builder().includes(route.points.map { it.latLng() }).build()
                        val d = resources.displayMetrics.density
                        val height = view.height
                        if (height > 0 && view.width > 0) {
                            val gap = minOf((42*d).toInt(),view.width/6)
                            controller.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds,gap,
                                minOf((125*d).toInt(),height/5),gap,minOf((247*d).toInt(),height/2)),450)
                        }
                    }
                    target != null -> {
                        following = false
                        controller.easeCamera(CameraUpdateFactory.newLatLngZoom(target.latLng(),15.0),400)
                    }
                }
            }
            LaunchedEffect(trip.guide,trip.carActive,trip.voiceMode,trip.paused) {
                view.keepScreenOn = trip.guide != null && !trip.paused && !trip.carActive
                if (trip.guide == null || trip.carActive || trip.paused || !trip.speak) speech.stop()
            }
            MapScreen(trip, layers, point, gpsOk, via, { via = null }, speech, view, dark(), theme, loading, scaleMeters = scaleMeters, status = status, speed = speed, following = following && lastFix != null,
                choose = {
                    theme = it
                    prefs.edit { putString("theme", it.name) }
                    loadStyle()
                },
                retry = ::loadStyle,
                center = ::center,
                explore = remember(view) { ExploreMap(view,{ map },{ following },{ following = false }) },
                guidanceHint = guidanceHint,
                overview = {
                    val path = trip.route?.points
                    if (path != null && view.width > 0 && view.height > 0) {
                        following = false
                        val bounds = LatLngBounds.Builder().includes(path.map { it.latLng() }).build()
                        val horizontal = view.width / 8
                        val vertical = view.height / 4
                        map?.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds,horizontal,vertical,horizontal,vertical),450)
                    }
                },
                zoom = { map?.easeCamera(CameraUpdateFactory.zoomBy(it), 220) },
                explainLocation = explainLocation,
                answer = { accepted ->
                    explainLocation = false
                    if (accepted) permissions.launch(arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION))
                })
            PreviousPiMaps()
        }
    }

    // First start after the update over the old PiMaps: how many bookmarks were imported, then the
    // question about the old offline maps. Nothing is deleted without the tap on Elimina.
    @Composable
    private fun PreviousPiMaps() {
        val legacy = (application as PiMapsApp).legacy
        LaunchedEffect(legacy.imported) {
            legacy.imported?.let {
                Toast.makeText(this@MainActivity,resources.getQuantityString(R.plurals.legacy_imported,it,it),Toast.LENGTH_LONG).show()
                legacy.shown()
            }
        }
        if (legacy.asking && legacy.mapBytes > 0 && trip.guide == null) {
            androidx.compose.material3.AlertDialog(onDismissRequest = legacy::later,
                title = { androidx.compose.material3.Text(res(R.string.legacy_title)) },
                text = { androidx.compose.material3.Text(res(R.string.legacy_question,sizeLabel(legacy.mapBytes))) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        legacy.delete { freed,complete ->
                            Toast.makeText(this@MainActivity,res(if (complete) R.string.legacy_deleted else R.string.legacy_incomplete,
                                sizeLabel(freed)),Toast.LENGTH_LONG).show()
                        }
                    }) { androidx.compose.material3.Text(res(R.string.legacy_delete)) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = legacy::later) {
                        androidx.compose.material3.Text(res(R.string.legacy_later))
                    }
                })
        }
    }

    private fun dark() = when (theme) {
        ThemeChoice.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        ThemeChoice.DARK -> true
        ThemeChoice.LIGHT -> false
    }

    private fun loadStyle() {
        val controller = map ?: return
        val current = ++styleId
        loadStart = SystemClock.elapsedRealtime()
        recordedMap = false
        loading = Loading.WAIT
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, 20_000)
        controller.setStyle(org.maplibre.android.maps.Style.Builder().fromJson(phoneStyle(dark(),layers.kind))) {
            if (current == styleId && !isDestroyed) {
                handler.removeCallbacks(timeout)
                it.prepare(dark() || layers.kind == MapKind.PHOTO)
                timed(Event.STYLE_READY)
                loading = Loading.READY
                lastFix?.let(::showPosition)
            }
        }
    }

    private fun center() {
        following = true
        firstZoom = true
        if (!allowed()) {
            explainLocation = true
        } else {
            startTracking()
            lastFix?.let(::showPosition)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startTracking() {
        if (!started || !allowed() || watching) return
        val available = manager.allProviders
        try {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (provider !in available || (provider == LocationManager.GPS_PROVIDER && !precise())) continue
                manager.requestLocationUpdates(provider, 1000L, 0f, this, Looper.getMainLooper())
                watching = true
            }
            updateSignal()
        } catch (_: SecurityException) {
            Diagnostics.event(Event.LOCATION_DENIED)
            status = res(R.string.status_check_permissions)
        }
    }

    private fun updateSignal() {
        status = when {
            !watching -> res(R.string.status_unavailable)
            manager.getProviders(true).none {
                it == LocationManager.NETWORK_PROVIDER || (precise() && it == LocationManager.GPS_PROVIDER)
            } -> res(R.string.status_enable_location)
            !precise() -> res(R.string.status_approximate_search)
            else -> res(R.string.status_waiting)
        }
    }

    override fun onProviderEnabled(provider: String) { if (lastFix == null) updateSignal() }
    override fun onProviderDisabled(provider: String) {
        Diagnostics.event(Event.LOCATION_DISABLED)
        if (lastFix?.provider == provider) stale.run()
        if (lastFix == null) updateSignal()
    }
    @Deprecated("Compatibilità con Android 8 e 9")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onLocationChanged(location: Location) {
        if (!started) return
        val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        val old = lastFix
        if (age !in 0L until 10_000L) return
        if (old != null && (old.elapsedRealtimeNanos >= location.elapsedRealtimeNanos ||
                (old.provider == LocationManager.GPS_PROVIDER && location.provider != old.provider &&
                    location.elapsedRealtimeNanos - old.elapsedRealtimeNanos < 5_000_000_000L))) return
        lastFix = location
        val gps = location.provider == LocationManager.GPS_PROVIDER
        val now = SystemClock.elapsedRealtime()
        if (gps) metrics.fix()
        if (!trip.carActive && trip.guide != null) trip.receive(location,speech)
        if (Diagnostics.enabled && (old == null || old.provider != location.provider || now - lastSample >= 10000)) {
            lastSample = now
            Diagnostics.event(if (gps) Event.GPS else Event.NETWORK_LOCATION, location.accuracy.toLong())
        }
        speed = if (gps && location.hasSpeed() && location.speed.isFinite() && location.speed >= 0 &&
            (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond <= 3f))
            (location.speed * 3.6).roundToInt() else null
        status = when {
            !precise() -> res(R.string.status_approximate)
            gps -> res(R.string.status_gps, location.accuracy.roundToInt())
            else -> res(R.string.status_network, location.accuracy.roundToInt())
        }
        handler.removeCallbacks(stale)
        handler.postDelayed(stale, (if (gps) 12_000L else 35_000L) - age)
        showPosition(location)
    }

    private fun vehicleStyle(): LocationComponentOptions {
        val icon = Vehicle.entries[trip.vehicle].icon
        return LocationComponentOptions.builder(this).gpsDrawable(icon).foregroundDrawable(icon)
            .backgroundDrawable(R.drawable.nav_empty).accuracyAlpha(0.10f).build()
    }

    @SuppressLint("MissingPermission")
    private fun showPosition(fix: Location) {
        val estimated = fix.provider == "estimate"
        if (!estimated && trip.estimate != null) return
        val controller = map ?: return
        if (!started || !allowed() || loading != Loading.READY) return
        val style = controller.style ?: return
        val component = controller.locationComponent
        if (!component.isLocationComponentActivated) {
            component.activateLocationComponent(LocationComponentActivationOptions.builder(this, style)
                .locationComponentOptions(vehicleStyle())
                .useDefaultLocationEngine(false).build())
            component.addOnLocationClickListener { trip.pickingVehicle = true }
        }
        component.isLocationComponentEnabled = true
        val stable = if (estimated || trip.guide != null && fix.trusted() && (fix.velocity() ?: 0.0) >= 1.2) {
            displayFix.reset()
            null
        } else displayFix.update(fix.place(),fix.elapsedRealtimeNanos/1_000_000L,
            fix.accuracy.toDouble(),fix.velocity(),fix.trusted())
        val steady = displayFix.stationary
        if (steady && speed != null) speed = 0
        val mode = if (!steady && fix.hasBearing() && fix.speed > 1.5f) RenderMode.GPS else RenderMode.NORMAL
        if (component.renderMode != mode) component.renderMode = mode
        // Snap only the displayed position. Keep raw observations for reroute decisions.
        val guide = trip.guide
        val shown = if (guide != null && !trip.paused && trip.update?.matched == true &&
            fix.trusted() && fix.accuracy <= 20 && (fix.velocity() ?: 0.0) > 1.5) {
            val road = guide.route.pointAt(guide.progress)
            if (road.distance(fix.place()) <= 12.0) Location(fix).apply {
                latitude = road.lat
                longitude = road.lon
            } else fix
        } else if (stable != null) Location(fix).apply {
            latitude = stable.lat
            longitude = stable.lon
            if (steady) {
                removeBearing()
                speed = 0f
                accuracy = maxOf(accuracy,fix.distanceTo(this))
            }
        } else fix
        component.forceLocationUpdate(shown)
        if (following && !trip.paused) {
            val point = LatLng(shown.latitude, shown.longitude)
            val driving = trip.guide != null
            val current = controller.cameraPosition
            if (!driving && !firstZoom && steady && (current.target?.distanceTo(point) ?: 10.0) < 1) return
            val update = if (driving && (fix.trusted() || estimated)) {
                val motion = shown.velocity() ?: 0.0
                val moving = motion > 2 && fix.hasBearing() &&
                    (!fix.hasBearingAccuracy() || fix.bearingAccuracyDegrees <= 35f)
                val next = trip.update?.takeIf { it.matched }?.distance ?: Double.MAX_VALUE
                val zoom = driveZoom(motion,next)
                val tilt = 0.0
                val heading = if (moving) fix.bearing.toDouble() else current.bearing
                val target = if (!firstZoom && motion < 0.8 && current.target?.distanceTo(point)?.let { it < 7 } == true)
                    current.target else point
                CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(current)
                    .target(target).zoom(zoom).tilt(tilt).bearing(heading)
                    .padding(0.0,view.height * 0.19,0.0,0.0).build())
            } else if (driving) {
                // An uncertain fix may center the preview once, never drive guidance.
                if (!firstZoom || !fix.hasAccuracy() || fix.accuracy > 100) return
                CameraUpdateFactory.newLatLngZoom(point, if (fix.accuracy <= 50) 15.0 else 13.5)
            } else if (firstZoom) CameraUpdateFactory.newLatLngZoom(point, if (precise()) 16.0 else 12.0)
                else CameraUpdateFactory.newLatLng(point)
            if (trip.eco) controller.moveCamera(update) else controller.easeCamera(update, if (driving) 850 else 500)
            firstZoom = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun hidePosition() {
        map?.locationComponent?.let {
            if (it.isLocationComponentActivated) it.isLocationComponentEnabled = false
        }
    }

    override fun onStart() {
        super.onStart()
        view.onStart()
        startedScreen = true
        GuideService.visible = true
        started = true
        Diagnostics.event(Event.FOREGROUND)
        Diagnostics.network()
        startTracking()
    }

    override fun onResume() {
        super.onResume()
        view.onResume()
        if (GuideService.running) GuideService.permissionRevision++
    }
    override fun onPause() { view.onPause(); super.onPause() }
    override fun onStop() {
        Diagnostics.event(Event.BACKGROUND)
        startedScreen = false
        GuideService.visible = false
        metrics.stop()
        speech.stop()
        if (trip.guide != null && !trip.carActive && !GuideService.running) trip.interruptFix()
        started = false
        if (watching) manager.removeUpdates(this)
        watching = false
        handler.removeCallbacks(stale)
        displayFix.reset()
        lastFix = null
        speed = null
        hidePosition()
        view.onStop()
        if (!isChangingConfigurations) view.onLowMemory()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        view.onSaveInstanceState(outState)
        outState.putBoolean("follow", following)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::view.isInitialized && !isDestroyed) {
            reducePrefetch = true
            Diagnostics.event(Event.MEMORY_PRESSURE)
            view.onLowMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        reducePrefetch = true
        Diagnostics.event(Event.MEMORY_PRESSURE)
        view.onLowMemory()
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        speech.release()
        metrics.stop()
        map = null
        view.onDestroy()
        super.onDestroy()
    }
}
