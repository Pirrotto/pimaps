package app.pimaps.next

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.maplibre.android.maps.MapView

private val navy = Color(0xFF0B1726)
private val ice = Color(0xFFF2F2F7)

@Composable
internal fun MapScreen(
    trip: Journey, model: MapLayers, point: Place?, gpsOk: Boolean, via: Place?, clearVia: () -> Unit, speech: Speech,
    view: MapView, dark: Boolean, theme: ThemeChoice, loading: Loading, scaleMeters: Double,
    explore: ExploreMap, overview: () -> Unit, guidanceHint: String, status: String, speed: Int?, following: Boolean,
    choose: (ThemeChoice) -> Unit, retry: () -> Unit, center: () -> Unit, zoom: (Double) -> Unit,
    explainLocation: Boolean, answer: (Boolean) -> Unit
) {
    val colors = if (dark) darkColorScheme(primary = ice, onPrimary = navy, primaryContainer = Color(0xFF414146),
            onPrimaryContainer = ice, surfaceVariant = Color(0xFF2C2C2E), onSurfaceVariant = Color(0xFFCEDCE6),
            surfaceContainerHigh = Color(0xFF232426), surface = Color(0xFF1C1C1E), onSurface = ice)
        else lightColorScheme(primary = Color(0xFF232831), onPrimary = Color.White,
            primaryContainer = Color(0xFFE5E8ED), onPrimaryContainer = navy, surfaceVariant = Color(0xFFF0F3F6),
            surfaceContainerHigh = Color.White, surface = Color.White, onSurface = navy)
    var settings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var diagnostics by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    var layers by remember { mutableStateOf(false) }
    var credits by remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalEco provides trip.eco) {
    MaterialTheme(colorScheme = colors) {
        Box(Modifier.fillMaxSize().background(colors.surface).safeDrawingPadding()) {
            var mapHeight by remember { mutableIntStateOf(0) }
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().onSizeChanged { mapHeight = it.height })
            val planning = trip.destination != null
            val driving = trip.guide != null
            val bottom = 148.dp
            if (!planning && status == res(R.string.status_gps_lost)) {
                Surface(Modifier.align(Alignment.TopCenter).padding(top = 76.dp),
                    shape = RoundedCornerShape(16.dp),shadowElevation = 0.dp) {
                    Text(status,Modifier.padding(12.dp))
                }
            }
            if (driving) {
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = bottom),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (following && mapHeight > 550 * view.resources.displayMetrics.density) Panel(shape = CircleShape) {
                    MapButton("Mostra tutto il percorso", overview, Symbol.OVERVIEW,52)
                }
                Panel(shape = CircleShape) {
                    MapButton(if (following) "Posizione centrata" else "Centra la mia posizione", center, Symbol.TARGET,52)
                }
            }
            if (speed != null && gpsOk && !trip.paused) Panel(
                Modifier.align(Alignment.BottomStart).padding(start = 14.dp,bottom = bottom), CircleShape
            ) {
                Text("$speed km/h",Modifier.padding(horizontal = 16.dp,vertical = 12.dp),
                    fontWeight = FontWeight.Bold,fontSize = 17.sp)
            }
            }
            TravelControls(trip,explore,point,gpsOk,guidanceHint,via,clearVia,center,speech,loading == Loading.READY,home = { dockHeight ->
                val heightDp = mapHeight / androidx.compose.ui.platform.LocalDensity.current.density
                val tall = heightDp > 475 && dockHeight.value < 210
                if (tall && scaleMeters.isFinite() && scaleMeters >= 1.0 && loading == Loading.READY) {
                    val meters = generateSequence(1L) { it*10 }.take(9)
                        .flatMap { sequenceOf(it,2*it,5*it) }.last { it <= scaleMeters }
                    val width = (100*meters/scaleMeters).dp
                    val label = if (meters >= 1000) "${meters/1000} km" else "$meters m"
                    Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp,bottom = dockHeight + 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(label,color = colors.onSurface,fontSize = 12.sp,fontWeight = FontWeight.Bold,
                            modifier = Modifier.background(colors.surface,CircleShape).padding(horizontal = 6.dp))
                        Canvas(Modifier.size(width,7.dp)) {
                            for ((ink,stroke) in listOf(colors.surface to 4.dp,colors.onSurface to 2.dp)) {
                                val h = size.height-2.dp.toPx()
                                drawLine(ink,Offset(0f,h),Offset(size.width,h),stroke.toPx())
                                for (x in listOf(0f,size.width)) drawLine(ink,Offset(x,0f),Offset(x,h),stroke.toPx())
                            }
                        }
                    }
                }
                Panel(Modifier.align(Alignment.TopEnd).padding(top = 14.dp,end = 14.dp),
                    CircleShape,floating = true) {
                    MapButton("Livelli mappa",{ layers = true },Symbol.LAYERS)
                }
                if (heightDp > dockHeight.value + 166) Column(Modifier.align(Alignment.BottomEnd).padding(end = 14.dp,bottom = dockHeight + 44.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (trip.zoomButtons && heightDp > dockHeight.value + 340) {
                        Panel(shape = CircleShape,floating = true) { MapButton("Ingrandisci",{ zoom(1.0) },Symbol.PLUS) }
                        Panel(shape = CircleShape,floating = true) { MapButton("Riduci",{ zoom(-1.0) },Symbol.MINUS) }
                    }
                    Panel(shape = CircleShape,floating = true) {
                        MapButton("Centra la mia posizione",center,Symbol.TARGET,54)
                    }
                }
            }) { settings = true }
            if (loading == Loading.READY) MapCredit(dark,model.kind,!settings && !explainLocation) { credits = true }
            if (trip.pickingVehicle) Vehicles(trip)
            if (loading != Loading.READY) {
                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(18.dp), shadowElevation = 0.dp) {
                    if (loading == Loading.WAIT) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Carico la mappa…", Modifier.padding(start = 12.dp))
                        }
                    } else {
                        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Mappa non disponibile", fontWeight = FontWeight.Bold)
                            Text("Controlla la connessione.")
                            TextButton(onClick = retry) { Text("Riprova") }
                        }
                    }
                }
            }
        }
        if (layers) LayersSheet(model,trip) { layers = false }
        if (explainLocation) {
            AlertDialog(
                onDismissRequest = { answer(false) },
                title = { Text("Mostrare la tua posizione?") },
                text = { Text("PiMaps usa il GPS per centrarti sulla mappa e mostrare la velocità. Durante la guida il GPS resta attivo anche a schermo spento fino a pausa o fine viaggio. OpenFreeMap riceve richieste per l’area visualizzata, da cui può dedurre la tua zona. Puoi esplorare la mappa anche senza GPS.") },
                confirmButton = { TextButton(onClick = { answer(true) }) { Text("Continua") } },
                dismissButton = { TextButton(onClick = { answer(false) }) { Text("Ora no") } }
            )
        }
        if (diagnostics) DiagnosticsDialog { diagnostics = false }
        if (settings) SettingsScreen(trip,theme,choose,{ settings = false },
            { diagnostics = true },{ credits = true })
        if (credits) {
            val browser = LocalUriHandler.current
            AlertDialog(onDismissRequest = { credits = false }, title = { Text("Crediti e licenze") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for ((name, url) in listOf(
                            "© OpenStreetMap contributors · ODbL" to "https://www.openstreetmap.org/copyright",
                            "Ricerca · Photon" to "https://photon.komoot.io/",
                            "Percorsi · OSRM / FOSSGIS" to "https://routing.openstreetmap.de/",
                            "NASA GIBS · Blue Marble" to "https://www.earthdata.nasa.gov/data/tools/gibs",
                            "SWISSIMAGE · ©swisstopo" to "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices",
                            "Mapzen · fonti del rilievo" to "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
                            "OpenFreeMap" to "https://openfreemap.org/",
                            "© OpenMapTiles" to "https://openmaptiles.org/",
                            "Schema · CC BY 4.0" to "https://creativecommons.org/licenses/by/4.0/",
                            "MapLibre Native · BSD" to "https://github.com/maplibre/maplibre-native/blob/main/LICENSE.md",
                            "AndroidX · Apache 2.0" to "https://www.apache.org/licenses/LICENSE-2.0",
                            "Kotlin · Apache 2.0" to "https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt"
                        )) {
                            TextButton(onClick = { runCatching { browser.openUri(url) } }) { Text(name) }
                        }
                        Text(terrainCredit,fontSize = 12.sp,lineHeight = 16.sp)
                    }
                }, confirmButton = { TextButton(onClick = { credits = false }) { Text("Chiudi") } })
        }
    }
}

}

internal enum class Symbol { BOOKMARK, PLUS, MINUS, TARGET, SETTINGS, OVERVIEW, LAYERS }

@Composable
internal fun MapButton(label: String, action: () -> Unit, symbol: Symbol, side: Int = 50) {
    val ink = LocalContentColor.current
    IconButton(onClick = action, modifier = Modifier.size(side.dp).semantics { contentDescription = label }) {
        Canvas(Modifier.size(24.dp)) {
            val u = size.width / 24
            fun line(x: Int, y: Int, x2: Int, y2: Int) =
                drawLine(ink, Offset(x*u, y*u), Offset(x2*u, y2*u), 2*u, StrokeCap.Round)
            when (symbol) {
                Symbol.BOOKMARK -> {
                    line(5,3,19,3); line(19,3,19,21); line(19,21,12,16)
                    line(12,16,5,21); line(5,21,5,3)
                }
                Symbol.LAYERS -> {
                    line(2,8,12,3); line(12,3,22,8); line(22,8,12,13); line(12,13,2,8)
                    for (y in listOf(12,16)) { line(2,y,12,y+5); line(12,y+5,22,y) }
                }
                Symbol.OVERVIEW -> {
                    for (x in listOf(3,21)) for (y in listOf(3,21)) {
                        line(x,y,x,if (y == 3) 9 else 15)
                        line(x,y,if (x == 3) 9 else 15,y)
                    }
                    line(7,16,12,10)
                    line(12,10,16,13)
                }
                Symbol.SETTINGS -> {
                    drawCircle(ink,3*u,style = Stroke(1.8f*u))
                    drawCircle(ink,8*u,style = Stroke(1.9f*u))
                    for (i in 0..7) {
                        val angle = Math.PI*i/4
                        val ray = Offset(kotlin.math.cos(angle).toFloat(),kotlin.math.sin(angle).toFloat())
                        drawLine(ink,center + ray*(8*u),center + ray*(10*u),2.8f*u,StrokeCap.Round)
                    }
                }
                Symbol.TARGET -> {
                    drawCircle(ink, 8*u, style = Stroke(2*u))
                    drawCircle(ink, 3*u)
                    line(12,1,12,4)
                    line(12,20,12,23)
                    line(1,12,4,12)
                    line(20,12,23,12)
                }
                else -> {
                    line(4,12,20,12)
                    if (symbol == Symbol.PLUS) line(12,4,12,20)
                }
            }
        }
    }
}

@Composable
internal fun AccessOption(name: String, detail: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).toggleable(value,role = Role.Switch,onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(name,Modifier.weight(1f),fontWeight = FontWeight.SemiBold)
        Switch(checked = value,onCheckedChange = null)
    }
    Text(detail,Modifier.padding(bottom = 14.dp),fontSize = 13.sp,lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
