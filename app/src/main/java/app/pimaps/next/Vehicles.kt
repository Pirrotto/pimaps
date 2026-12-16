package app.pimaps.next

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

internal enum class Vehicle(val label: String,val icon: Int) {
    ARROW("Freccia PiMaps",R.drawable.ic_vehicle),
    DOT("Punto blu",R.drawable.nav_dot),
    SPORT("Sportiva",R.drawable.nav_sport),
    SUV("SUV",R.drawable.nav_suv),
    KART("Mario sul kart",R.drawable.nav_kart),
    BAT("Batmobile",R.drawable.nav_bat),
    TRAIL("Fuoristrada",R.drawable.nav_trail)
}

@Composable internal fun Vehicles(trip: Journey) {
    fun close() { trip.pickingVehicle = false }
    AlertDialog(onDismissRequest = ::close,title = { Text("Scegli il veicolo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Vehicle.entries.chunked(2).forEach { choices ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choices.forEach { item ->
                            val chosen = trip.vehicle == item.ordinal
                            Surface(color = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(18.dp),modifier = Modifier.weight(1f).clickable {
                                    trip.chooseVehicle(item.ordinal)
                                    close()
                                }) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally,modifier = Modifier.padding(8.dp)) {
                                    Image(painterResource(item.icon),null,Modifier.size(48.dp))
                                    Text((if (chosen) "✓ " else "") + item.label,style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                        if (choices.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        },confirmButton = { TextButton(onClick = ::close) { Text("Chiudi") } })
}
