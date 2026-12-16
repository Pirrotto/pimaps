package app.pimaps.next

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

internal suspend fun Journey.lookup(text: String, auto: Boolean): List<Place> {
    if (auto) delay(900)
    return withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val rows = Online.search(text) { isActive && searchConsent && (!auto || suggest) }
        ensureActive()
        Diagnostics.event(EventLog.Event.SEARCH_MS,SystemClock.elapsedRealtime()-start)
        rows
    }
}

@Composable
internal fun InlineSearch(trip: Journey, initial: String, settings: () -> Unit, close: () -> Unit,
    origin: Place?, along: Guide? = null, shortcut: ((String) -> Unit)? = null, choose: (Place) -> Unit = trip::pick) {
    var query by rememberSaveable { mutableStateOf(initial) }
    var edited by rememberSaveable { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf(emptyList<Place>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val q = query.trim()
    val local = remember(q,trip.saved,trip.recent) {
        val favorites = trip.saved.filter { (k,p) -> "$k ${p.name}".matchesSearch(q) }.values
        (favorites + trip.recent.filter { it.name.matchesSearch(q) }).distinctBy { it.coords() }
    }
    var nearby by remember { mutableStateOf<List<Place>>(emptyList()) }
    LaunchedEffect(local,along) {
        nearby = if (along == null) local else withContext(Dispatchers.Default) {
            along.route.ahead(local,along.progress)
        }
    }
    fun dismiss() { keyboard?.hide(); close() }
    fun select(p: Place) { dismiss(); choose(p) }
    fun submit() {
        val pair = q.split(',').map { it.trim().toDoubleOrNull() }
        if (pair.size == 2 && pair.all { it != null }) {
            val point = runCatching { Place("Coordinate scelte",pair[0]!!,pair[1]!!) }.getOrNull()
            if (point != null) select(point) else message = "Coordinate non valide"
        } else if (!trip.searchConsent) settings()
        else if (q.length >= 2) { keyboard?.hide(); request++ }
    }
    BackHandler { dismiss() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(q,request,trip.searchConsent,trip.suggest,along) {
        list = emptyList()
        message = ""
        busy = false
        val auto = request == 0
        if (!trip.searchConsent || q.length < 2 || (auto && (!edited || !trip.suggest || q.length < 3 ||
            q.all { it in "-+.0123456789, " }))) return@LaunchedEffect
        busy = true
        try {
            val results = trip.lookup(q,auto).ranked(q,origin)
            list = if (along == null) results else withContext(Dispatchers.Default) {
                along.route.ahead(results,along.progress)
            }
            if (list.isEmpty()) message = if (along != null) "Nessun risultato vicino al percorso. Aggiungi la città."
                else "Nessun risultato. Aggiungi la città."
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            Diagnostics.event(EventLog.Event.SEARCH_FAILED)
            message = "Ricerca online non disponibile. Riprova o scegli sulla mappa."
        } finally { if (isActive) busy = false }
    }
    Panel(lift = true) {
        Column(Modifier.fillMaxWidth()) {
            val ink = MaterialTheme.colorScheme.onSurface
            TextField(query, { edited = true; query = it.take(160); request = 0 },singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                leadingIcon = { TextButton(onClick = ::dismiss) { Text("←",color = ink,fontSize = 25.sp) } },
                trailingIcon = { TextButton(onClick = { if (q.isEmpty()) dismiss() else { query = ""; request = 0 } }) { Text("×",color = ink,fontSize = 22.sp) } },
                placeholder = { Text(if (along != null) "Cerca una tappa" else "Dove andiamo?",color = ink) },
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = ink,unfocusedTextColor = ink,cursorColor = ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (q.isEmpty() && shortcut != null) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        for (key in listOf("Casa","Lavoro","Preferiti","Recenti")) {
                            TextButton(onClick = { keyboard?.hide(); shortcut(key) }) {
                                if (key != "Recenti") ShortcutIcon(key)
                                Text(key,Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                }
                if (!trip.searchConsent || !trip.suggest)
                    TextButton(onClick = settings) { Text(if (!trip.searchConsent) "Attiva ricerca online" else "Attiva suggerimenti online",color = MaterialTheme.colorScheme.primary) }
                val rows = (nearby.take(if (list.isEmpty()) 10 else 3)+list).distinctBy { it.coords() }.take(10)
                if (q.isEmpty() && rows.isNotEmpty()) Text("Salvati e recenti",Modifier.padding(14.dp),fontWeight = FontWeight.Bold)
                for (p in rows) {
                    Column(Modifier.fillMaxWidth().clickable { select(p) }.padding(horizontal = 18.dp,vertical = 10.dp)) {
                        Text((when (p) { in trip.saved.values -> "★  "; in trip.recent -> "◷  "; else -> "●  " })+p.name.substringBefore(","),fontWeight = FontWeight.Bold,fontSize = 17.sp)
                        val rest = listOfNotNull(p.kind.takeIf { it.isNotBlank() },
                            origin?.let { distanceLabel(it.distance(p)) + " in linea d’aria" },
                            p.name.substringAfter(", ","").takeIf { it.isNotBlank() }).joinToString(" · ")
                        if (rest.isNotEmpty()) Text(rest,Modifier.padding(start = 22.dp),fontSize = 14.sp)
                    }
                    HorizontalDivider()
                }
                if (message.isNotBlank() && rows.isEmpty()) Text(message,Modifier.padding(14.dp))
                if (q.length >= 2) TextButton(onClick = ::submit,modifier = Modifier.fillMaxWidth()) {
                    Text("Cerca",color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
