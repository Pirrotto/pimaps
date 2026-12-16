package app.pimaps.next

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException

private enum class Shelf { SMALL, HOME, GRID, LIST }

@Composable
internal fun BoxScope.ExploreHome(trip: Journey, explore: ExploreMap, point: Place?, ready: Boolean,
    settings: () -> Unit, dictate: () -> Unit, shortcut: (String) -> Unit,
    controls: @Composable BoxScope.(Dp) -> Unit, search: (String) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(Shelf.HOME) }
    var key by rememberSaveable { mutableStateOf("") }
    var refresh by rememberSaveable { mutableIntStateOf(0) }
    var dock by remember { mutableStateOf(150.dp) }
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    fun back() {
        mode = when(mode) {
            Shelf.LIST -> Shelf.GRID
            Shelf.GRID -> Shelf.HOME
            else -> Shelf.SMALL
        }
    }
    BackHandler(mode != Shelf.SMALL) { back() }
    controls(dock)
    Panel(Modifier.align(Alignment.TopStart).padding(14.dp),RoundedCornerShape(17.dp),tap = settings) {
        Box(Modifier.size(50.dp),contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_pimaps),"Impostazioni PiMaps",Modifier.size(36.dp))
        }
    }
    BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 30.dp)) {
        val height = maxHeight
        val short = height < 440.dp
        val width = if (short) 425.dp else 520.dp
        Panel(Modifier.align(Alignment.BottomCenter).widthIn(max = width).fillMaxWidth()
            .heightIn(max = height * (if (short) .72f else .52f))
            .onSizeChanged { dock = with(density) { it.height.toDp() } },
            RoundedCornerShape(topStart = 26.dp,topEnd = 26.dp,bottomStart = 12.dp,bottomEnd = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                fun toggle() { if (mode == Shelf.SMALL) mode = Shelf.HOME else back() }
                Box(Modifier.fillMaxWidth().height(24.dp).clickable(onClick = ::toggle)
                    .semantics { contentDescription = if (mode == Shelf.SMALL) "Espandi pannello" else "Riduci pannello" }
                    .pointerInput(mode) {
                        var offset = 0f
                        detectVerticalDragGestures(onDragStart = { offset = 0f },onDragEnd = {
                            if (offset > 14.dp.toPx()) back()
                            if (offset < -14.dp.toPx()) {
                                if (mode == Shelf.SMALL) mode = Shelf.HOME
                                else if (mode == Shelf.HOME) mode = Shelf.GRID
                            }
                        }) { change,dy -> change.consume(); offset += dy }
                    },contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp,4.dp).background(colors.onSurface.copy(alpha = .38f),RoundedCornerShape(4.dp)))
                }
                when (mode) {
                    Shelf.HOME, Shelf.SMALL -> {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            SearchPill({ search("") },dictate)
                            if (mode == Shelf.HOME) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                for (label in listOf("Casa","Lavoro","Salvati","Esplora")) {
                                    val active = label == "Esplora"
                                    Surface(onClick = { if (active) mode = Shelf.GRID else shortcut(label) },
                                        modifier = Modifier.weight(1f),shape = RoundedCornerShape(17.dp),
                                        color = colors.surface,
                                        contentColor = colors.onSurface) {
                                        Column(Modifier.padding(vertical = 5.dp),horizontalAlignment = Alignment.CenterHorizontally) {
                                            ShortcutIcon(label)
                                            Text(label,Modifier.padding(top = 4.dp),fontSize = 13.sp,lineHeight = 17.sp,
                                                fontWeight = FontWeight.Medium,maxLines = 1,overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            } else Spacer(Modifier.height(8.dp))
                        }
                    }
                    Shelf.GRID -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Esplora",Modifier.weight(1f),fontWeight = FontWeight.SemiBold,fontSize = 23.sp)
                            TextButton(onClick = { mode = Shelf.HOME }) { Text("Chiudi") }
                        }
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                            for (row in categories.keys.chunked(3)) {
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (category in row) {
                                        Surface(onClick = { key = category; refresh = 0; mode = Shelf.LIST },
                                            modifier = Modifier.weight(1f),shape = RoundedCornerShape(16.dp),
                                            color = colors.surfaceVariant,contentColor = colors.onSurface) {
                                            Column(Modifier.padding(vertical = 12.dp),horizontalAlignment = Alignment.CenterHorizontally) {
                                                val badge = remember(category) { badgeBitmap(category).asImageBitmap() }
                                                Image(badge,null,Modifier.size(30.dp))
                                                Text(if (category == "Supermercati") "Spesa" else category,
                                                    Modifier.padding(top = 6.dp),fontSize = 13.sp,fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Shelf.LIST -> {
                        var area by remember(key,refresh,ready) { mutableStateOf<Area?>(null) }
                        var busy by remember(key,refresh,ready) { mutableStateOf(true) }
                        DisposableEffect(explore,key,refresh,ready) { onDispose { explore.clear() } }
                        LaunchedEffect(key,refresh,ready) {
                            if (!ready) return@LaunchedEffect
                            try { area = explore.find(key,point,refresh > 0) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { Diagnostics.event(EventLog.Event.AREA_ERROR) }
                            finally { busy = false }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = ::back) { Text("‹ Esplora") }
                            Text(key,Modifier.weight(1f),maxLines = 1,overflow = TextOverflow.Ellipsis,fontWeight = FontWeight.Bold)
                            TextButton(onClick = { mode = Shelf.HOME }) { Text("Chiudi") }
                        }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        val result = area
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
                            Text(when {
                                busy -> "Carico i luoghi della zona…"
                                result == null -> "Zona cambiata o non disponibile. Riprova qui."
                                !result.complete -> "Dati parziali. Controlla la connessione e riprova."
                                result.rows.isEmpty() -> "Nessun luogo di questa categoria nei dati caricati."
                                else -> "Distanze dal centro della ricerca · in linea d’aria"
                            },fontSize = 13.sp,lineHeight = 17.sp)
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                TextButton(onClick = { refresh++ },enabled = ready && !busy) { Text("Cerca in questa zona") }
                                TextButton(onClick = { search(key) }) { Text("Cerca per nome") }
                            }
                            if (result != null) for (place in result.rows) {
                                HorizontalDivider()
                                Row(Modifier.fillMaxWidth().clickable { trip.pick(place) }.heightIn(min = 54.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(place.name,Modifier.weight(1f).padding(end = 10.dp),maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,fontWeight = FontWeight.Medium)
                                    Text(distanceLabel(result.center.distance(place)),color = colors.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
