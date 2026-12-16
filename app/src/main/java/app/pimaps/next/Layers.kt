package app.pimaps.next

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal class MapLayers(val change: () -> Unit, val traffic: () -> String?) {
    var kind by mutableStateOf(MapKind.ROAD)
    var cycle by mutableStateOf(false)
    var transit by mutableStateOf(false)
    var blocks by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LayersSheet(model: MapLayers, trip: Journey, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val browser = LocalUriHandler.current
    var link by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close,containerColor = colors.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tipo di mappa",Modifier.weight(1f),fontSize = 21.sp,fontWeight = FontWeight.Bold)
                TextButton(onClick = close) { Text("Fine") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MapKind.entries.forEachIndexed { i,item ->
                    Tile(item.label,i,model.kind == item) {
                        if (model.kind != item) { model.kind = item; model.change() }
                    }
                }
            }
            Text("Satellite usa NASA a scala mondiale e foto aeree swisstopo in Svizzera. Rilievo usa Mapzen su AWS. Se scegli una vista, i fornitori ricevono richieste per la zona visualizzata.",
                fontSize = 13.sp,lineHeight = 17.sp,color = colors.onSurfaceVariant)
            HorizontalDivider()
            Text("Dettagli",fontSize = 19.sp,fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("Ciclabili",3,model.cycle) { model.cycle = !model.cycle }
                Tile("Ferrovie",4,model.transit) { model.transit = !model.transit }
                Tile("Edifici 3D",5,model.blocks) { model.blocks = !model.blocks }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("Luoghi",6,trip.showPlaces) { trip.places(!trip.showPlaces) }
                if (trip.trafficLink) Tile("Traffico ↗",7,false) { link = model.traffic(); failed = link == null }
                Spacer(Modifier.weight(if (trip.trafficLink) 1f else 2f))
            }
            if (model.blocks) Text("Ingrandisci fino al quartiere e inclina con due dita per vedere gli edifici.",fontSize = 13.sp)
            if (failed) Text("Impossibile aprire la vista traffico.",color = colors.error)
            Spacer(Modifier.height(18.dp))
        }
        link?.let { url ->
            AlertDialog(onDismissRequest = { link = null },title = { Text("Aprire Google Maps?") },
                text = { Text("Google riceverà il centro approssimativo della mappa e lo zoom. Il traffico si apre fuori da PiMaps e non modifica i tempi di viaggio.") },
                confirmButton = { TextButton(onClick = {
                    link = null
                    failed = runCatching { browser.openUri(url) }.isFailure
                }) { Text("Apri") } },dismissButton = { TextButton(onClick = { link = null }) { Text("Annulla") } })
        }
    }
}

@Composable
private fun RowScope.Tile(title: String, index: Int, active: Boolean, tap: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).semantics { selected = active }.clickable(onClick = tap),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(Modifier.fillMaxWidth().height(if (index < 3) 76.dp else 54.dp),
            color = palette.surfaceVariant,shape = RoundedCornerShape(16.dp),
            border = if (active) BorderStroke(2.dp,palette.onSurface) else null) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                fun road(y: Float, end: Float, ink: Color, thickness: Float) =
                    drawLine(ink,Offset(0f,h*y),Offset(w,h*end),thickness.dp.toPx())
                if (index < 3) {
                    drawRect(listOf(Color(0xFFA8C2B6),Color(0xFF354C39),Color(0xFF9FA987))[index])
                    if (index == 1) for (k in 0..18) drawCircle(Color(0x80668E45),h*.25f,Offset((k*17%23)*w/23,(k*9%17)*h/17))
                    if (index == 2) for (k in 1..8) drawOval(Color(0xFF566848),Offset(w*(.55f-.06f*k),h*(.45f-.095f*k)),Size(w*.12f*k,h*.19f*k),style = Stroke(2f))
                    if (index == 0) road(.45f,.8f,Color(0xFF63A6DB),11f)
                    road(.9f,.18f,Color.White,if (index == 0) 5f else 1.5f)
                    road(.1f,.95f,Color.White,1.5f)
                } else if (index == 5) {
                    for (i in 0..2) {
                        val v = (.28f + i*.18f)*h
                        drawRoundRect(palette.onSurface,Offset(w*(.23f+.2f*i),h*.83f-v),Size(w*.14f,v),CornerRadius(4f))
                    }
                } else if (index == 6) {
                    for (i in 0..2) drawCircle(listOf(Color(0xFF2888F4),Color(0xFFF88325),Color(0xFF009971))[i],h*.135f,
                        Offset(w*(.3f+.2f*i),h*(if (i == 1) .35f else .63f)))
                } else {
                    road(.22f,.85f,palette.onSurface.copy(alpha=.35f),2f)
                    road(.85f,.22f,when(index) { 3 -> Color(0xFF00AA83); 4 -> Color(0xFFB181FA); else -> Color(0xFFE47A28) },4f)
                    if (index == 7) drawLine(Color(0xFFDD4944),Offset(0f,h*.85f),Offset(w*.5f,h*.535f),4.dp.toPx())
                }
            }
        }
        Text(title,Modifier.padding(top = 6.dp),fontSize = 14.sp,fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
    }
}
