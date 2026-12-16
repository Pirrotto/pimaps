package app.pimaps.next

import android.content.Intent
import androidx.core.net.toUri
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val clock = DateTimeFormatter.ofPattern("HH:mm")
internal fun eta(seconds: Double) = LocalTime.now().plusSeconds(seconds.toLong()).format(clock)
private val card = RoundedCornerShape(22.dp)

@Composable
private fun Prompt(title: String, text: String, ok: String, dismiss: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { Button(onClick = accept) { Text(ok) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Annulla") } })
}

@Composable
internal fun SearchPill(search: () -> Unit, mic: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = search).heightIn(min = 54.dp).padding(start = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(22.dp)) {
                    val u = size.width / 24
                    drawCircle(ink,7*u,Offset(10*u,10*u),style = Stroke(2*u))
                    drawLine(ink,Offset(15*u,15*u),Offset(21*u,21*u),2*u,StrokeCap.Round)
                }
                Text("Dove andiamo?",Modifier.padding(start = 10.dp),maxLines = 1,
                    overflow = TextOverflow.Ellipsis,fontSize = 18.sp,color = ink)
            }
            IconButton(onClick = mic, modifier = Modifier.semantics { contentDescription = "Detta destinazione" }) {
                Canvas(Modifier.size(24.dp)) {
                    val u = size.width/24
                    drawLine(ink,Offset(12*u,5*u),Offset(12*u,11*u),7*u,StrokeCap.Round)
                    drawArc(ink,0f,180f,false,Offset(5*u,4*u),Size(14*u,14*u),style = Stroke(2*u))
                    drawLine(ink,Offset(12*u,18*u),Offset(12*u,22*u),2*u)
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.TravelControls(trip: Journey, explore: ExploreMap, point: Place?, precise: Boolean, guidanceHint: String, via: Place?,
    clearVia: () -> Unit, center: () -> Unit, speech: Speech, ready: Boolean, home: @Composable BoxScope.(androidx.compose.ui.unit.Dp) -> Unit, settings: () -> Unit) {
    var dialog by rememberSaveable { mutableStateOf("") }
    // Role, saved key and place waiting for "Replace" when Casa or Lavoro is already set.
    var roleChange by remember { mutableStateOf<Triple<String,String,Place>?>(null) }
    var dictated by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val end = trip.destination
    val route = trip.route
    val driving = trip.guide != null
    var expanded by remember(end,driving) { mutableStateOf(false) }

    var stop by remember { mutableStateOf<Place?>(null) }
    LaunchedEffect(driving,end) { if (!driving && dialog == "along") dialog = "" }
    val speechInput = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        dictated = it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        dialog = "search"
    }
    fun close() { dialog = "" }
    fun exit() {
        speech.stop()
        trip.pick(null)
        close()
    }
    fun calculate() {
        val origin = trip.previewOrigin ?: point ?: return
        if (trip.routingConsent) trip.request(origin) else settings()
    }
    BackHandler(enabled = end != null && dialog.isEmpty()) {
        if (expanded) expanded = false else if (driving) dialog = "stop" else exit()
    }
    fun dictate() {
            if (!trip.voiceConsent) { settings(); return }
            try {
                speechInput.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"it-IT")
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true))
            } catch (_: Exception) {
                Toast.makeText(context,res(R.string.toast_dictation),Toast.LENGTH_SHORT).show()
                dictated = ""
                dialog = "search"
            }
        }
    LaunchedEffect(end) {
        if (end != null && dialog in listOf("search","saved","recent")) close()
    }
    if (end == null) {
        fun shortcut(key: String) {
            val saved = trip.saved[key]
            when {
                key == "Recenti" -> dialog = "recent"
                saved != null && key in listOf("Casa","Lavoro") -> { trip.pick(saved); close() }
                else -> dialog = "saved"
            }
        }
        if (dialog == "search") {
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp).padding(bottom = 32.dp)) {
                InlineSearch(trip,dictated,settings,::close,point,shortcut = ::shortcut)
            }
        } else {
            ExploreHome(trip,explore,point,ready,settings,::dictate,::shortcut,home) { query ->
                dictated = query
                dialog = "search"
            }
        }
    } else if (driving && route != null) {
        val audioInk = MaterialTheme.colorScheme.primary
        Panel(Modifier.align(Alignment.TopEnd).padding(top = 160.dp,end = 16.dp), CircleShape) {
            IconButton(onClick = {
                trip.cycleAudio()
                speech.stop()
                Toast.makeText(context,trip.audioLabel,Toast.LENGTH_SHORT).show()
            },modifier = Modifier.size(54.dp).semantics { contentDescription = trip.audioLabel }) {
                Canvas(Modifier.size(25.dp)) {
                    val u = size.width/24
                    val ink = audioInk
                    val horn = Path().apply {
                        moveTo(2*u,9*u); lineTo(6*u,9*u); lineTo(12*u,4*u)
                        lineTo(12*u,20*u); lineTo(6*u,15*u); lineTo(2*u,15*u); close()
                    }
                    drawPath(horn,ink)
                    if (trip.voiceMode == 2) {
                        drawLine(ink,Offset(15*u,9*u),Offset(22*u,16*u),2*u)
                        drawLine(ink,Offset(15*u,16*u),Offset(22*u,9*u),2*u)
                    } else for (r in listOf(6,10).take(2-trip.voiceMode))
                        drawArc(ink,-48f,96f,false,Offset((11-r)*u,(12-r)*u),Size(2*r*u,2*r*u),style = Stroke(2*u))
                }
            }
        }
        val update = trip.update
        val cue = update?.cue ?: route.cues.first()
        val arrived = update?.arrived == true
        val title = when {
            arrived -> res(R.string.guide_arrived_short)
            trip.paused -> res(R.string.guide_paused)
            trip.estimate != null -> res(R.string.guide_estimated)
            !precise -> guidanceHint
            update == null -> res(R.string.guide_checking)
            trip.busy -> res(R.string.guide_rerouting)
            update.offRoad -> trip.message.ifBlank { res(R.string.guide_off_route) }
            !update.matched -> res(R.string.guide_checking)
            else -> cue.text
        }
        Panel(Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth(),lift = true) {
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment = Alignment.CenterVertically) {
                if (!arrived && precise && update?.matched == true && !trip.paused) {
                    Text(cue.symbol,fontSize = 46.sp,fontWeight = FontWeight.Bold,color = MaterialTheme.colorScheme.primary)
                    VerticalDivider(Modifier.padding(horizontal = 15.dp).height(48.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (!arrived && precise && update?.matched == true && !trip.paused)
                        Text(distanceLabel(update.distance),fontSize = 34.sp,lineHeight = 38.sp,fontWeight = FontWeight.Bold)
                    val split = if (title == cue.text) listOf(" verso "," su ").firstOrNull { it in title } else null
                    Text(if (split == null) title else title.substringBefore(split),fontSize = 18.sp,
                        lineHeight = 22.sp,maxLines = 2,overflow = TextOverflow.Ellipsis)
                    if (split != null) Text(title.substringAfter(split),color = MaterialTheme.colorScheme.primary,
                        fontSize = 17.sp,fontWeight = FontWeight.SemiBold,maxLines = 1,overflow = TextOverflow.Ellipsis)
                    if (precise && update?.matched == true && !arrived && !trip.paused &&
                        update.distance <= 650 && cue.lanes.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            cue.lanes.forEachIndexed { i, lane ->
                                Text(lane.symbol,Modifier.weight(1f).semantics {
                                    contentDescription = "Corsia ${i+1}" + if (lane.valid) " consigliata" else ""
                                },maxLines = 1,fontSize = 18.sp,
                                    fontWeight = if (lane.valid) FontWeight.Bold else FontWeight.Normal,
                                    color = if (lane.valid) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha=0.55f),
                                    textDecoration = if (lane.valid) androidx.compose.ui.text.style.TextDecoration.Underline else null)
                            }
                        }
                    }
                    if (precise && update?.matched == true && update.distance <= 200 && !arrived &&
                        !trip.paused && cue.lanes.isEmpty()) {
                        update.following?.takeIf { it.meters-cue.meters in 5.0..150.0 }?.let { second ->
                            Text("Poi  ${second.symbol}   ${distanceLabel(second.meters-cue.meters)}",
                                fontSize = 14.sp,color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if ((!precise || trip.estimate != null) && !arrived && !trip.paused) Text(if (trip.estimate != null) "GPS assente · Indicazioni sospese" else "Guida automatica con segnale stabile",
                        fontSize = 13.sp,lineHeight = 16.sp,maxLines = 2)
                }
            }
        }
        Panel(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 10.dp,end = 10.dp,bottom = 34.dp),
            lift = true) {
            Column(Modifier.fillMaxWidth()) {
            if (!arrived) Box(Modifier.fillMaxWidth().height(20.dp).clickable { expanded = !expanded }
                .semantics { contentDescription = "Opzioni viaggio" }
                .pointerInput(Unit) { detectVerticalDragGestures { change,dy ->
                    change.consume()
                    if (dy != 0f) expanded = dy < 0
                } },contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp,4.dp).background(MaterialTheme.colorScheme.outlineVariant,CircleShape))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp,vertical = 6.dp),verticalAlignment = Alignment.CenterVertically) {
                val sec = update?.seconds ?: route.seconds
                Column(Modifier.weight(1f)) {
                    Text(when { arrived -> res(R.string.eta_arrival); trip.paused -> res(R.string.eta_pause)
                        trip.estimate != null -> res(R.string.eta_no_gps); else -> res(R.string.eta_arrival_at, eta(sec)) },
                        fontSize = 23.sp,lineHeight = 28.sp,fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(durationLabel(sec),distanceLabel(update?.remaining ?: route.meters),route.trafficNote())
                        .joinToString(" · "),fontSize = 14.sp)
                    if (GuideService.failed && !arrived) Text(res(R.string.keep_open),fontSize = 12.sp)
                    if (speech.available == false) Text(res(R.string.voice_missing),fontSize = 12.sp)
                }
                if (!arrived) TextButton(onClick = {
                    if (trip.paused) trip.resume() else { speech.stop(); trip.pause() }
                }) { Text(if (trip.paused) "Riprendi" else "Pausa") }
                OutlinedButton(onClick = { if (arrived) exit() else dialog = "stop" },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "Termina guida" },
                    shape = CircleShape,contentPadding = PaddingValues(0.dp)) { Text("×",fontSize = 28.sp) }
            }
            if (expanded && !arrived) {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = {
                        if (!trip.routingConsent) settings() else dialog = "along"
                    },enabled = !trip.busy && !trip.paused && precise && point != null) {
                        Text(if (trip.guide?.pendingVia == null) "Cerca una tappa" else "Cambia tappa")
                    }
                    TextButton(onClick = { trip.pickingVehicle = true }) { Text("Veicolo") }
                    if (trip.trafficLink) TextButton(onClick = { dialog = "traffic" }) { Text("Traffico Google ↗") }
                }
            }
            }
        }
        if (dialog == "along") {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                InlineSearch(trip,"",settings,::close,point,trip.guide) { stop = it }
            }
        }
        stop?.let { place ->
            Prompt(if (trip.guide?.pendingVia == null) "Aggiungere la tappa?" else "Sostituire la tappa?",
                place.name + "\nOSRM riceverà posizione, tappa e destinazione per aggiornare il percorso.",
                "Conferma",{ stop = null }) {
                if (precise && point != null && !trip.paused && !trip.busy && trip.routingConsent && trip.update?.arrived != true) {
                    trip.request(point,place,automatic = true)
                    expanded = false
                } else Toast.makeText(context,res(R.string.toast_wait_gps),Toast.LENGTH_SHORT).show()
                stop = null
            }
        }
    } else {
        var details by rememberSaveable(end.name) { mutableStateOf(false) }
        Panel(Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth(),lift = true) {
            Row(Modifier.padding(start = 14.dp),verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    Text("●  La tua posizione",color = MaterialTheme.colorScheme.primary,fontSize = 14.sp)
                    HorizontalDivider(Modifier.padding(vertical = 5.dp))
                    Text(end.name,maxLines = 2,overflow = TextOverflow.Ellipsis,fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = { dialog = "save" }) { Text("Salva") }
                IconButton(onClick = ::exit) { Text("×",fontSize = 25.sp) }
            }
        }
        BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 25.dp)) {
            val available = maxHeight
            val height by androidx.compose.animation.core.animateDpAsState(
                available * (if (details) 0.78f else if (route == null) 0.48f else 0.61f),
                animationSpec = androidx.compose.animation.core.tween(if (trip.eco) 0 else 200),label = "Pannello")
            Panel(Modifier.fillMaxWidth().heightIn(max = height),shape = RoundedCornerShape(topStart = 26.dp,topEnd = 26.dp),lift = true) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().height(32.dp)
                        .clickable { details = !details }
                        .semantics { contentDescription = if (details) "Riduci scheda" else "Espandi scheda" }
                        .pointerInput(end,route) {
                            var drag = 0f
                            detectVerticalDragGestures(onDragStart = { drag = 0f },onDragEnd = {
                                if (kotlin.math.abs(drag) >= 14.dp.toPx()) details = drag < 0
                            }) { change,dy -> change.consume(); drag += dy }
                        },contentAlignment = Alignment.Center) {
                        Box(Modifier.size(45.dp,4.dp).background(MaterialTheme.colorScheme.outlineVariant,card))
                    }
                    if (trip.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (trip.message.isNotEmpty()) Text(trip.message,color = MaterialTheme.colorScheme.error)
                    if (route == null) {
                        Text(end.name.substringBefore(","),fontWeight = FontWeight.Bold,fontSize = 21.sp,maxLines = 2,overflow = TextOverflow.Ellipsis)
                        val contextLine = listOfNotNull(end.kind.takeIf { it.isNotBlank() },
                            point?.let { distanceLabel(it.distance(end)) + " in linea d’aria" }).joinToString(" · ")
                        if (contextLine.isNotEmpty()) Text(contextLine,color = MaterialTheme.colorScheme.primary,fontSize = 14.sp)
                        Text(if (point == null) "Serve la posizione di partenza" else if (precise) "Dalla tua posizione" else "Partenza approssimativa",
                            fontWeight = FontWeight.Bold)
                        Text("In auto · Stima senza traffico in tempo reale",fontSize = 13.sp)
                        Button(onClick = { if (point == null) center() else calculate() },
                            enabled = ready && !trip.busy,modifier = Modifier.fillMaxWidth()) {
                            Text(if (point == null) "Trova la mia posizione" else if (!trip.routingConsent) "Attiva percorsi in Impostazioni" else "Calcola percorso")
                        }
                        PlacePanel(end,trip,settings,{ dialog = "save" })
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(durationLabel(route.seconds),fontWeight = FontWeight.Bold,fontSize = 29.sp)
                            Text(distanceLabel(route.meters),Modifier.padding(start = 16.dp),fontSize = 17.sp)
                        }
                        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                            val arrival = res(R.string.eta_arrival_at,eta(route.seconds))
                            Text(route.trafficNote()?.let { "$arrival · $it" } ?: "$arrival\n${route.road.label}",
                                Modifier.weight(1f),fontSize = 13.sp,lineHeight = 17.sp)
                            if (trip.trafficLink) TextButton(onClick = { dialog = "traffic" }) { Text("Traffico Google ↗") }
                        }
                        val gap = route.points.last().distance(end)
                        if (gap > 70) Text("La strada termina a ${distanceLabel(gap)} dalla meta.")
                        if (speech.available == false) Text("Voce italiana assente. Guida solo visiva.")
                        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { details = !details },modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                Text(if (details) "Riduci" else "Dettagli")
                            }
                            Button(onClick = {
                                if (trip.route === route && !trip.busy) {
                                    trip.start()
                                    if (point == null && !trip.carActive) center()
                                }
                            },enabled = !trip.busy,modifier = Modifier.weight(1.4f).heightIn(min = 50.dp)) {
                                Text("Avvia",fontSize = 18.sp,fontWeight = FontWeight.Bold)
                            }
                        }
                        if (trip.routes.isNotEmpty()) {
                            trip.routes.forEachIndexed { i, option ->
                                val active = trip.selected == i
                                Surface(onClick = { trip.select(i) },shape = RoundedCornerShape(14.dp),
                                    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (active) "✓  " else "○  ")
                                        Column(Modifier.weight(1f)) {
                                            Text(routeTitle(trip.routes,i),fontWeight = FontWeight.Bold)
                                            Text(option.comparison(trip.routes.minBy { it.seconds }),fontSize = 13.sp,fontWeight = FontWeight.Medium)
                                            Text(option.summary.replace(";",","),fontSize = 13.sp,maxLines = 2,overflow = TextOverflow.Ellipsis)
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(durationLabel(option.seconds),fontWeight = FontWeight.Bold)
                                            Text(listOfNotNull(eta(option.seconds),option.trafficNote()).joinToString(" · "),fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                        if (details) {
                            Text("Tieni premuta la mappa per confrontare una deviazione.",fontSize = 14.sp)
                            route.cues.forEachIndexed { i, cue ->
                                HorizontalDivider()
                                val previous = route.cues.getOrNull(i-1)?.meters ?: 0.0
                                Text("${cue.symbol}  Tra ${distanceLabel(cue.meters-previous)} · ${cue.text}",fontSize = 15.sp)
                            }
                        }
                    }
                }
            }
        }
    }
    if (via != null) Prompt("Confronta itinerari","Inviare anche il punto selezionato a OSRM e confrontare il tragitto con quello diretto?",
        "Calcola",clearVia) {
        trip.previewOrigin?.let { trip.request(it,via) }
        clearVia()
    }
    when (dialog) {

        "traffic" -> Prompt("Traffico in Google Maps",
            "Apri la zona del percorso in Google Maps. Il link contiene solo il centro approssimativo e lo zoom. La copertura varia e i tempi di PiMaps restano invariati.",
            "Apri",::close) {
            close()
            route?.let {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW,it.trafficUrl().toUri()))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(context,res(R.string.toast_browser),Toast.LENGTH_LONG).show()
                }
            }
        }
        "stop" -> Prompt("Terminare la guida?","Si interromperanno le indicazioni e i ricalcoli.","Termina",::close,::exit)
        "save" -> if (end != null) AlertDialog(onDismissRequest = ::close,title = { Text("Salva sul telefono") },
            text = { Column {
                for (k in listOf("Casa","Lavoro","Preferiti")) {
                    TextButton(onClick = {
                        val id = if (k == "Preferiti") "p:" + end.coords() else k
                        trip.save(id,end)
                        close()
                        Toast.makeText(context,res(R.string.toast_saved),Toast.LENGTH_SHORT).show()
                    }) { Text(if (k in trip.saved) "Sostituisci $k" else k) }
                }
            } },confirmButton = { TextButton(onClick = ::close) { Text("Chiudi") } })
        "recent" -> {
            val rows = trip.recent
            AlertDialog(onDismissRequest = ::close,title = { Text("Recenti") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Destinazioni avviate in questa sessione.",fontSize = 13.sp)
                    if (rows.isEmpty()) Text("Nessun viaggio recente",Modifier.padding(vertical = 12.dp))
                    rows.forEach { place ->
                        HorizontalDivider()
                        Column(Modifier.fillMaxWidth().clickable { trip.pick(place); close() }.padding(vertical = 12.dp)) {
                            Text(place.name,fontWeight = FontWeight.Medium)
                            if (point != null) Text(distanceLabel(point.distance(place)) + " in linea d’aria",fontSize = 13.sp)
                        }
                    }
                } },dismissButton = {
                    if (rows.isNotEmpty()) TextButton(onClick = trip::clearRecent) { Text("Cancella") }
                },confirmButton = { TextButton(onClick = ::close) { Text("Chiudi") } })
        }
        "saved" -> AlertDialog(onDismissRequest = ::close,title = { Text("Luoghi salvati") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Cerca un indirizzo o tieni premuto sulla mappa, poi tocca Salva per impostare Casa, Lavoro o un preferito.")
                trip.saved.forEach { (key,p) ->
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text((if (key.startsWith("p:")) "" else "${roleLabel(key)} · ")+p.name,
                            Modifier.weight(1f).clickable { trip.pick(p); close() }.padding(vertical = 12.dp))
                        if (key.startsWith("p:")) {
                            var menu by remember { mutableStateOf(false) }
                            Box {
                                TextButton(onClick = { menu = true },
                                    modifier = Modifier.semantics { contentDescription = res(R.string.saved_more,p.name) }) { Text("⋮") }
                                DropdownMenu(expanded = menu,onDismissRequest = { menu = false }) {
                                    for ((role,label) in listOf("Casa" to R.string.saved_set_home,"Lavoro" to R.string.saved_set_work)) {
                                        DropdownMenuItem(text = { Text(res(label)) },onClick = {
                                            menu = false
                                            if (role in trip.saved) roleChange = Triple(role,key,p) else trip.assignRole(role,key,p)
                                        })
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { trip.save(key,null) }) { Text("Rimuovi") }
                    }
                }
            } },confirmButton = { TextButton(onClick = ::close) { Text("Chiudi") } })
    }
    roleChange?.let { (role,key,place) ->
        val current = trip.saved[role]
        AlertDialog(onDismissRequest = { roleChange = null },
            title = { Text(res(R.string.saved_replace_title,roleLabel(role))) },
            text = { Text(res(R.string.saved_replace_text,roleLabel(role),current?.name.orEmpty())) },
            confirmButton = { Button(onClick = { trip.assignRole(role,key,place); roleChange = null }) { Text(res(R.string.saved_replace)) } },
            dismissButton = { TextButton(onClick = { roleChange = null }) { Text(res(R.string.action_cancel)) } })
    }
}

internal fun roleLabel(key: String) = when (key) {
    "Casa" -> res(R.string.role_home)
    "Lavoro" -> res(R.string.role_work)
    else -> key
}

@Composable
internal fun ShortcutIcon(key: String) {
    val ink = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        val stroke = Stroke(2*u,cap = StrokeCap.Round)
        val path = Path()
        when (key) {
            "Esplora" -> {
                drawCircle(ink,10*u,style = stroke)
                path.moveTo(16*u,7*u); path.lineTo(10*u,10*u); path.lineTo(7*u,17*u); path.lineTo(14*u,14*u)
            }
            "Salvati" -> {
                path.moveTo(5*u,3*u); path.lineTo(19*u,3*u); path.lineTo(19*u,21*u)
                path.lineTo(12*u,16*u); path.lineTo(5*u,21*u)
            }
            "Casa" -> {
                path.moveTo(2*u,11*u); path.lineTo(12*u,2*u); path.lineTo(22*u,11*u)
                path.lineTo(20*u,11*u); path.lineTo(20*u,21*u); path.lineTo(14*u,21*u)
                path.lineTo(14*u,15*u); path.lineTo(10*u,15*u); path.lineTo(10*u,21*u)
                path.lineTo(4*u,21*u); path.lineTo(4*u,11*u)
            }
            "Lavoro" -> {
                drawRoundRect(ink,Offset(2*u,7*u),Size(20*u,14*u),androidx.compose.ui.geometry.CornerRadius(2*u),style = stroke)
                path.moveTo(8*u,7*u); path.lineTo(8*u,3*u); path.lineTo(16*u,3*u); path.lineTo(16*u,7*u)
            }
            else -> for (i in 0..9) {
                val angle = Math.PI*i/5
                val r = if (i%2 == 0) 10 else 5.5
                val x = (12+r.toDouble()*kotlin.math.sin(angle)).toFloat()*u
                val y = (12-r.toDouble()*kotlin.math.cos(angle)).toFloat()*u
                if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
            }
        }
        path.close()
        drawPath(path,ink,style = stroke)
    }
}
