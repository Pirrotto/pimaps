package app.pimaps.next

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import android.text.Html
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.*

private data class Photo(val bitmap: Bitmap,val credit: String,val url: String)

private fun commons(url: String): ByteArray {
    require(URL(url).let { it.protocol == "https" && it.host in setOf("commons.wikimedia.org","upload.wikimedia.org","www.wikidata.org") })
    val c = URL(url).openConnection() as HttpURLConnection
    c.instanceFollowRedirects = false
    c.connectTimeout = 6000
    c.readTimeout = 8000
    c.setRequestProperty("User-Agent","PiMaps/${BuildConfig.VERSION_NAME} (https://github.com/Pirrotto/pimaps)")
    try {
        require(c.responseCode == 200)
        return c.inputStream.use { stream ->
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                require(bytes.size()+n <= 1600000)
                bytes.write(buffer,0,n)
            }
            bytes.toByteArray()
        }
    } finally { c.disconnect() }
}

private suspend fun picture(tags: JSONObject,trip: Journey): Photo? {
    var file = tags.optString("wikimedia_commons").ifBlank { tags.optString("image") }
    val id = tags.optString("wikidata")
    if (trip.info && !file.startsWith("File:") && id.matches(Regex("Q[0-9]+"))) {
        currentCoroutineContext().ensureActive()
        val entity = commons("https://www.wikidata.org/wiki/Special:EntityData/$id.json")
        val image = JSONObject(String(entity,Charsets.UTF_8)).getJSONObject("entities").getJSONObject(id)
            .getJSONObject("claims").getJSONArray("P18").getJSONObject(0).getJSONObject("mainsnak")
            .getJSONObject("datavalue").getString("value")
        file = "File:"+image
    }
    currentCoroutineContext().ensureActive()
    if (!file.startsWith("File:") || !trip.info) return null
    val data = commons("https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=500&titles="+Uri.encode(file))
    val image = JSONObject(String(data,Charsets.UTF_8)).getJSONObject("query").getJSONArray("pages")
        .getJSONObject(0).getJSONArray("imageinfo").getJSONObject(0)
    val meta = image.getJSONObject("extmetadata")
    fun value(key: String) = Html.fromHtml(meta.optJSONObject(key)?.optString("value").orEmpty(),Html.FROM_HTML_MODE_LEGACY).toString().trim()
    val author = value("Artist")
    val license = value("LicenseShortName")
    if (!trip.info || author.isBlank() || license.isBlank() || image.optInt("thumbheight") !in 1..1200) return null
    currentCoroutineContext().ensureActive()
    val bytes = commons(image.getString("thumburl"))
    val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return null
    return Photo(bitmap,"$author · $license · Commons","https://commons.wikimedia.org/wiki/"+Uri.encode(file))
}

@Composable
internal fun PlacePanel(place: Place,trip: Journey,settings: () -> Unit, save: () -> Unit) {
    val ctx = LocalContext.current
    fun launch(intent: Intent) {
        runCatching { ctx.startActivity(intent) }.onFailure { Toast.makeText(ctx,res(R.string.toast_app_missing),Toast.LENGTH_SHORT).show() }
    }
    fun open(url: String) = launch(Intent(Intent.ACTION_VIEW,url.toUri()))
    var tags by remember(place,trip.info) { mutableStateOf(JSONObject()) }
    var photo by remember(place,trip.info) { mutableStateOf<Photo?>(null) }
    var state by remember(place,trip.info) { mutableStateOf("") }
    var match by remember(place,trip.info,trip.searchConsent) { mutableStateOf(false) }
    LaunchedEffect(place,trip.info,match) {
        if (!trip.info || (place.osm.isBlank() && !match)) return@LaunchedEffect
        state = "Carico i dettagli…"
        try {
            val id = place.osm.ifBlank {
                trip.lookup(place.name,false).filter { it.name.substringBefore(",").equals(place.name,true) &&
                    it.distance(place) < 80 && it.osm.isNotEmpty() }.singleOrNull()?.osm.orEmpty()
            }
            if (id.isEmpty()) { state = "Nessuna corrispondenza certa"; return@LaunchedEffect }
            tags = withContext(Dispatchers.IO) { Online.details(id) { isActive && trip.info } }
            state = ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { state = "Dettagli non disponibili"; return@LaunchedEffect }
        photo = withContext(Dispatchers.IO) { runCatching { picture(tags,trip) }.getOrNull() }
    }
    val address = listOf(tags.optString("addr:street"),tags.optString("addr:housenumber"),
        tags.optString("addr:postcode"),tags.optString("addr:city")).filter { it.isNotBlank() }.joinToString(" ")
    if (address.isNotBlank()) Text(address,fontWeight = FontWeight.Medium)
    val amenities = listOfNotNull(
        when (tags.optString("wheelchair")) {
            "yes" -> "Accessibile in sedia a rotelle"
            "limited" -> "Accessibilità parziale"
            "no" -> "Non accessibile in sedia a rotelle"
            else -> null
        },
        "Wi-Fi".takeIf { tags.optString("internet_access") == "wlan" },
        "Da asporto".takeIf { tags.optString("takeaway") == "yes" },
        "Consegna".takeIf { tags.optString("delivery") == "yes" }
    )
    if (amenities.isNotEmpty()) Text(amenities.joinToString(" · "),fontSize = 14.sp)
    if (!trip.info && (place.kind.isNotBlank() || place.osm.isNotBlank())) TextButton(onClick = settings) { Text("Attiva dettagli e foto") }
    if (trip.info && place.osm.isBlank() && !match) TextButton(onClick = {
        if (trip.searchConsent) match = true else settings()
    }) { Text(if (trip.searchConsent) "Cerca dettagli per nome" else "Attiva ricerca online") }
    if (state.isNotEmpty()) Text(state,fontSize = 13.sp)
    val phone = tags.optString("contact:phone").ifBlank { tags.optString("phone") }.substringBefore(";")
    val site = tags.optString("contact:website").ifBlank { tags.optString("website") }
    val hours = tags.optString("opening_hours")
    if (hours.isNotBlank()) Text(if (hours == "24/7") "Aperto 24 ore" else "Orari · $hours",fontSize = 14.sp)
    photo?.let { p ->
        Image(p.bitmap.asImageBitmap(),place.name,Modifier.fillMaxWidth().height(132.dp)
            .clip(RoundedCornerShape(15.dp)).clickable { open(p.url) },contentScale = ContentScale.Fit)
        Text(p.credit,Modifier.clickable { open(p.url) },fontSize = 12.sp)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (phone.isNotBlank() && phone.all { it.isDigit() || it in " +-()." })
            OutlinedButton(onClick = { launch(Intent(Intent.ACTION_DIAL,Uri.fromParts("tel",phone,null))) }) { Text("Chiama") }
        if (site.startsWith("https://") || site.startsWith("http://"))
            OutlinedButton(onClick = { open(site) }) { Text("Sito web") }
        OutlinedButton(onClick = save) { Text("Salva") }
        OutlinedButton(onClick = {
            val link = "https://www.openstreetmap.org/?mlat="+place.lat+"&mlon="+place.lon
            launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT,place.name+" "+link),"Condividi luogo"))
        }) { Text("Condividi") }
    }
}
