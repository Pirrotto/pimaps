package app.pimaps.next

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.PathParser
import androidx.core.net.toUri
import kotlinx.coroutines.*

private enum class SectionPage(val title: String, val icon: String) {
    STYLE("Aspetto","M12 2A10 10 0 1 0 12 22A10 10 0 1 0 12 2M12 2V22M15 5V19M18 7V17"),
    MAP("Mappa","M2 6L9 3L15 6L22 3V18L15 21L9 18L2 21ZM9 3V18M15 6V21"),
    NAV("Navigazione","M3 11L21 3L13 21L11 13Z"),
    TRAFFIC("Traffico","M7 2H17V22H7ZM11 7H13M11 12H13M11 17H13"),
    SOUND("Voce e suoni","M3 9H7L12 5V19L7 15H3ZM16 9Q19 12 16 15M19 6Q25 12 19 18"),
    CAR("Android Auto","M3 11L6 5H18L21 11V18H3ZM3 11H21M7 14H8M16 14H17M5 18V20M19 18V20"),
    SEARCH("Ricerca","M10 3A7 7 0 1 0 10 17A7 7 0 1 0 10 3M15 15L21 21"),
    OFFLINE("Mappe offline","M12 3V16M7 11L12 16L17 11M3 16V21H21V16"),
    ECO("Prestazioni","M3 6H20V18H3ZM22 10V14M13 8L9 12H14L10 16"),
    PRIVACY("Privacy","M5 10H19V21H5ZM8 10V7A4 4 0 0 1 16 7V10M12 14V17"),
    LOG("Diagnostica","M2 12H7L10 4L14 20L17 12H22"),
    ABOUT("Informazioni","M12 2A10 10 0 1 0 12 22A10 10 0 1 0 12 2M12 11V17M12 7V7.4")
}

@Composable
private fun Entry(label: String, page: SectionPage? = null, detail: String = "", action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = action).heightIn(min = 56.dp).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (page != null) {
            val path = remember(page) { PathParser.createPathFromPathData(page.icon).asComposePath() }
            Box(Modifier.size(35.dp).background(colors.surfaceVariant,RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(21.dp)) {
                    val factor = size.width/24f
                    drawContext.canvas.save()
                    drawContext.canvas.scale(factor,factor)
                    drawPath(path,colors.onSurface,style = Stroke(1.9f,cap = StrokeCap.Round,join = StrokeJoin.Round))
                    drawContext.canvas.restore()
                }
            }
            Spacer(Modifier.width(13.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label,fontWeight = FontWeight.Medium)
            if (detail.isNotBlank()) Text(detail,color = colors.onSurfaceVariant,fontSize = 13.sp,lineHeight = 18.sp)
        }
        Text("›",fontSize = 24.sp,color = colors.onSurfaceVariant)
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected,role = Role.RadioButton,onClick = choose),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected,null)
        Text(label,Modifier.padding(start = 12.dp))
    }
}

private const val projectUrl = "https://github.com/Pirrotto/pimaps"
private val versionLabel get() = "Versione ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.BUILD_NUMBER}"

@Composable
internal fun SettingsScreen(trip: Journey, theme: ThemeChoice, choose: (ThemeChoice) -> Unit,
    close: () -> Unit, diagnostics: () -> Unit, credits: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<SectionPage?>(null) }
    var fromAbout by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    val menuScroll = rememberScrollState()
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query) { if (query.isNotEmpty()) menuScroll.scrollTo(0) }
    fun back() {
        if (page == null) close() else {
            page = if (fromAbout) SectionPage.ABOUT else null
            fromAbout = false
        }
    }
    fun open(intent: Intent) {
        runCatching { ctx.startActivity(intent) }.onFailure {
            Toast.makeText(ctx,"Azione non disponibile su questo dispositivo",Toast.LENGTH_SHORT).show()
        }
    }
    fun permissions() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,"package:${ctx.packageName}".toUri()))
    fun share(body: String) = open(Intent.createChooser(Intent(Intent.ACTION_SEND)
        .setType("text/plain").putExtra(Intent.EXTRA_TEXT,body),"Condividi"))
    Dialog(onDismissRequest = ::back,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxSize(),color = colors.surface) {
            Column(Modifier.safeDrawingPadding().widthIn(max = 680.dp).padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 62.dp),verticalAlignment = Alignment.CenterVertically) {
                    if (page != null) TextButton(onClick = ::back) { Text("‹ Indietro") }
                    Text(page?.title ?: "Impostazioni",Modifier.weight(1f),fontWeight = FontWeight.Bold,
                        fontSize = if (page == null) 26.sp else 20.sp)
                    if (page == null) TextButton(onClick = close) { Text("Fine") }
                }
                if (page == null) {
                    OutlinedTextField(query,{ query = it.take(60) },singleLine = true,
                        placeholder = { Text("Cerca nelle impostazioni") },
                        trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("×",fontSize = 22.sp) } },
                        shape = RoundedCornerShape(17.dp),modifier = Modifier.fillMaxWidth())
                }
                key(page) {
                    Column(Modifier.fillMaxWidth().verticalScroll(if (page == null) menuScroll else rememberScrollState())
                        .padding(vertical = 12.dp)) {
                        when (page) {
                            null -> {
                                val groups = listOf(
                                    "Personalizzazione" to listOf(SectionPage.STYLE,SectionPage.MAP),
                                    "In viaggio" to listOf(SectionPage.NAV,SectionPage.TRAFFIC,SectionPage.SOUND,SectionPage.CAR),
                                    "Servizi e dati" to listOf(SectionPage.SEARCH,SectionPage.OFFLINE,SectionPage.ECO),
                                    "App e assistenza" to listOf(SectionPage.PRIVACY,SectionPage.LOG,SectionPage.ABOUT))
                                var found = false
                                for ((title,items) in groups) {
                                    val matches = items.filter { "$title ${it.title} ${it.keywords()}".matchesSearch(query) }
                                    if (matches.isEmpty()) continue
                                    found = true
                                    Text(title,Modifier.padding(start = 6.dp,top = 14.dp,bottom = 7.dp),
                                        fontSize = 14.sp,fontWeight = FontWeight.SemiBold,color = colors.onSurfaceVariant)
                                    Surface(shape = RoundedCornerShape(20.dp),color = colors.surfaceVariant.copy(alpha = .58f)) {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 13.dp)
                                            .then(if (trip.eco) Modifier else Modifier.animateContentSize())) {
                                            matches.forEachIndexed { i,item ->
                                                if (i > 0) HorizontalDivider(Modifier.padding(start = 48.dp))
                                                val subtitle = when(item) {
                                                    SectionPage.STYLE -> theme.label + " · " + Vehicle.entries[trip.vehicle].label
                                                    SectionPage.SOUND -> trip.audioLabel
                                                    SectionPage.LOG -> if (Diagnostics.enabled) "Registrazione attiva" else "Registrazione disattivata"
                                                    SectionPage.ABOUT -> versionLabel
                                                    SectionPage.OFFLINE -> "Disponibilità e limiti"
                                                    else -> ""
                                                }
                                                Entry(item.title,item,subtitle) {
                                                    if (item == SectionPage.LOG) diagnostics() else page = item
                                                }
                                            }
                                        }
                                    }
                                }
                                if (!found) Text("Nessuna impostazione trovata",Modifier.padding(12.dp))
                            }
                            SectionPage.STYLE -> {
                                Text("Tema del telefono",fontWeight = FontWeight.Bold)
                                ThemeChoice.entries.forEach { item ->
                                    Choice(item.label,item == theme) { if (theme != item) choose(item) }
                                }
                                HorizontalDivider()
                                Entry("Indicatore sulla mappa",detail = Vehicle.entries[trip.vehicle].label) { trip.pickingVehicle = true }
                            }
                            SectionPage.MAP -> {
                                AccessOption("Nomi più grandi","Aumenta i nomi delle vie e dei luoghi sul telefono.",trip.largeNames,trip::largerNames)
                                AccessOption("Edifici","Mostra le sagome quando ingrandisci la mappa.",trip.buildings,trip::buildingsVisible)
                                AccessOption("Punti di interesse","I risultati di Esplora restano visibili durante la ricerca.",trip.showPlaces,trip::places)
                                AccessOption("Pulsanti zoom","Mostra + e − quando c’è spazio.",trip.zoomButtons,trip::zoomControls)
                                Entry("Crediti cartografici",action = credits)
                            }
                            SectionPage.NAV -> {
                                AccessOption("Percorsi online","OSRM di FOSSGIS riceve partenza, destinazione ed eventuale tappa. Per il ricalcolo riceve anche la nuova posizione.",trip.routingConsent,trip::allowRoutes)
                                Text("PiMaps confronta fino a tre itinerari in auto quando il servizio fornisce alternative. I tempi escludono il traffico in tempo reale.")
                                Entry("Notifiche di navigazione") {
                                    val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
                                    val channel = manager.getNotificationChannel(GuideService.CHANNEL)
                                    val blocked = manager.areNotificationsEnabled() && channel?.importance == android.app.NotificationManager.IMPORTANCE_NONE
                                    open(Intent(if (blocked) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE,ctx.packageName)
                                        .putExtra(Settings.EXTRA_CHANNEL_ID,GuideService.CHANNEL))
                                }
                            }
                            SectionPage.TRAFFIC -> {
                                AccessOption("Mostra collegamento al traffico","Nella scheda del percorso puoi aprire Google Maps dopo conferma. Il link contiene il centro approssimativo della zona e lo zoom.",trip.trafficLink,trip::externalTraffic)
                                Text("La consultazione esterna non modifica il percorso o l’orario di arrivo. Incidenti e chiusure in tempo reale non sono integrati.")
                            }
                            SectionPage.SOUND -> {
                                listOf(R.string.audio_voice,R.string.audio_alerts,R.string.audio_silent).forEachIndexed { i,label ->
                                    Choice(res(label),trip.voiceMode == i) { trip.selectAudio(i) }
                                }
                                Text(res(R.string.voice_in_use) + ": " + (Speech.inUse ?: res(R.string.voice_starting)),
                                    Modifier.padding(vertical = 6.dp))
                                Text("In modalità Solo avvisi viene annunciato l’arrivo. La voce dipende dal sintetizzatore del telefono.")
                                Entry("Volume e suoni di Android") { open(Intent(Settings.ACTION_SOUND_SETTINGS)) }
                            }
                            SectionPage.CAR -> CarPreferences(trip,::permissions)
                            SectionPage.SEARCH -> {
                                AccessOption("Ricerca online","Photon riceve il testo quando premi Cerca.",trip.searchConsent,trip::allowSearch)
                                if (trip.searchConsent) AccessOption("Suggerimenti online","Dopo almeno tre caratteri e una pausa, Photon riceve il testo parziale.",trip.suggest,trip::allowSuggestions)
                                AccessOption("Ricerca vocale","Il servizio di dettatura del telefono può elaborare l’audio online. Puoi verificare il testo prima di inviarlo.",trip.voiceConsent,trip::allowVoice)
                                AccessOption("Dettagli e foto","OpenStreetMap riceve l’identificativo del luogo. Wikidata e Wikimedia Commons possono ricevere identificativo e nome della foto. Cercando dettagli per nome lo invii a Photon.",trip.info,trip::allowInfo)
                                if (trip.recent.isNotEmpty()) TextButton(onClick = trip::clearRecent) { Text("Cancella viaggi recenti") }
                            }
                            SectionPage.OFFLINE -> {
                                Text("Il download di regioni non è disponibile in questa versione. La mappa può conservare temporaneamente zone già viste. Per nuove aree, ricerca online e ricalcolo serve una connessione. I luoghi salvati restano sul telefono.")
                                PreviousVersion((ctx.applicationContext as PiMapsApp).legacy)
                            }
                            SectionPage.ECO -> AccessOption("Modalità Eco","Limita la mappa a 30 fotogrammi al secondo e riduce i dati precaricati. In caso di memoria insufficiente PiMaps riduce automaticamente il precaricamento.",trip.eco,trip::setEconomy)
                            SectionPage.PRIVACY -> {
                                Text("PiMaps funziona senza account. Preferiti, impostazioni e log restano sul telefono. Puoi esportare i log dalla Diagnostica. I recenti durano per la sessione.")
                                Spacer(Modifier.height(14.dp))
                                Text("OpenFreeMap riceve richieste per l’area visualizzata. Satellite e Rilievo richiedono dati della zona anche a NASA, swisstopo o AWS, secondo la vista scelta. Durante la guida PiMaps usa la posizione anche a schermo spento fino alla pausa o alla fine del viaggio.")
                                Entry("Permessi Android",action = ::permissions)
                                Entry("Consensi di ricerca e foto") { page = SectionPage.SEARCH }
                                Entry("Consenso per i percorsi") { page = SectionPage.NAV }
                                Entry("Gestisci i log",action = diagnostics)
                            }
                            SectionPage.LOG -> Entry("Apri diagnostica",action = diagnostics)
                            SectionPage.ABOUT -> {
                                Image(painterResource(R.drawable.ic_pimaps),null,Modifier.size(74.dp).align(Alignment.CenterHorizontally))
                                Text("PiMaps",Modifier.align(Alignment.CenterHorizontally),fontSize = 25.sp,fontWeight = FontWeight.Bold)
                                Text(versionLabel,Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp))
                                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                                Text("Novità",fontWeight = FontWeight.Bold)
                                Text("Nuovo pannello Livelli, ricerca nelle impostazioni e indicatore più stabile da fermo.")
                                Entry("Controlla aggiornamenti ↗",detail = "Apri le release su GitHub.") { open(Intent(Intent.ACTION_VIEW,"$projectUrl/releases".toUri())) }
                                Entry("Privacy") { fromAbout = true; page = SectionPage.PRIVACY }
                                Entry("Licenze e crediti",action = credits)
                                Entry("Condividi PiMaps",detail = "Condividi il link al progetto") { share("PiMaps · $projectUrl") }
                                Entry("Segnala un problema",detail = "Scegli l’app con cui inviare il messaggio. Nessun log allegato.") {
                                    share("PiMaps · $versionLabel\nProblema riscontrato\n")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CarPreferences(trip: Journey, permissions: () -> Unit) {
    val ctx = LocalContext.current
    val permission = "com.google.android.gms.permission.CAR_SPEED"
    var permitted by remember { mutableStateOf(ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    Text(if (trip.carActive) "Android Auto collegato" else "Android Auto non collegato",fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(12.dp))
    Text("Se il veicolo lo supporta, la velocità aiuta a stimare la posizione in galleria. Uso locale e facoltativo. Dopo l’autorizzazione ricollega l’auto.")
    if (!permitted) TextButton(onClick = { request.launch(permission) }) { Text("Consenti velocità") }
    else Text("Permesso velocità concesso",Modifier.padding(vertical = 12.dp))
    Entry("Permessi Android",action = permissions)
}

private fun SectionPage.keywords() = when(this) {
    SectionPage.STYLE -> "tema notte giorno indicatore auto veicolo freccia"
    SectionPage.MAP -> "edifici nomi grandi zoom luoghi punti interesse crediti"
    SectionPage.NAV -> "percorsi online notifiche GPS ricalcolo"
    SectionPage.TRAFFIC -> "Google Maps collegamento"
    SectionPage.SOUND -> "silenzioso suoni audio volume avvisi"
    SectionPage.CAR -> "GPS velocità galleria permesso"
    SectionPage.SEARCH -> "suggerimenti online foto dettagli recenti dettatura"
    SectionPage.ECO -> "memoria risparmio batteria eco"
    SectionPage.PRIVACY -> "permessi posizione GPS consensi"
    SectionPage.LOG -> "log esporta errori"
    SectionPage.ABOUT -> "versione build aggiornamenti licenze crediti"
    SectionPage.OFFLINE -> "download regioni connessione"
}

// Settings > Mappe offline > Dati della versione precedente: places found, a new import (doubles are
// skipped) and the old offline maps, deleted only through the confirmation dialog.
@Composable
private fun PreviousVersion(legacy: Legacy) {
    val ctx = LocalContext.current
    if (legacy.foundPlaces == 0 && legacy.mapBytes == 0L) return
    Spacer(Modifier.height(14.dp))
    Text(res(R.string.legacy_settings),fontWeight = FontWeight.Bold)
    if (legacy.foundPlaces > 0) Text(ctx.resources.getQuantityString(R.plurals.legacy_places_found,
        legacy.foundPlaces,legacy.foundPlaces),Modifier.padding(top = 4.dp))
    Entry(res(R.string.legacy_reimport)) {
        legacy.reimport { added ->
            val text = if (added == 0) res(R.string.legacy_nothing_new)
                else ctx.resources.getQuantityString(R.plurals.legacy_reimported,added,added)
            android.widget.Toast.makeText(ctx,text,android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (legacy.mapBytes > 0) Entry(res(R.string.legacy_maps_delete),
        detail = res(R.string.legacy_settings_detail,sizeLabel(legacy.mapBytes))) { legacy.asking = true }
}
