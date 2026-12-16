package app.pimaps.next

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.*

internal data class Place(val name: String, val lat: Double, val lon: Double, val osm: String = "", val kind: String = "") {
    init { require(lat in -90.0..90.0 && lon in -180.0..180.0) }
    fun coords() = String.format(Locale.US, "%.6f,%.6f", lon, lat)
    fun distance(p: Place) = hypot((lat-p.lat)*111195, (lon-p.lon)*111195*cos(Math.toRadians(lat)))
}

// type, modifier and exit are OSRM's own maneuver fields; exitAngle is the travel angle around a
// roundabout (1..360) when the exit bearing is known, otherwise 0.
internal data class Cue(val meters: Double, val text: String, val symbol: String, val arrival: Boolean = false,
    val lanes: List<Lane> = emptyList(), val type: String = "", val modifier: String = "", val exit: Int = 0,
    val leftDriving: Boolean = false, val exitAngle: Int = 0)
internal data class Section(val meters: Double, val seconds: Double)
internal data class Match(val meters: Double, val error: Double)
internal class Route(
    val summary: String, val points: List<Place>, val offsets: List<Double>,
    val cues: List<Cue>, val sections: List<Section>, val via: Place?, val viaAt: Double
) {
    val meters get() = offsets.last()
    var road = RoadReview(emptyList())
    val seconds get() = sections.last().seconds + road.delay

    fun pointAt(progress: Double): Place {
        val at = progress.coerceIn(0.0,meters)
        val index = offsets.binarySearch(at)
        if (index >= 0) return points[index]
        val b = -index-1
        val a = b-1
        val fraction = (at-offsets[a])/(offsets[b]-offsets[a])
        return Place("",points[a].lat + fraction*(points[b].lat-points[a].lat),
            points[a].lon + fraction*(points[b].lon-points[a].lon))
    }

    fun timeLeft(progress: Double): Double {
        val i = sections.indexOfFirst { it.meters > progress }
        if (i < 0) return 0.0
        if (i == 0) return seconds
        val a = sections[i-1]
        val b = sections[i]
        return sections.last().seconds + road.delay * (1.0-progress/meters).coerceIn(0.0,1.0) - a.seconds - (b.seconds - a.seconds) * (progress-a.meters)/(b.meters-a.meters)
    }

    // Limit the search around the previous fix to avoid jumping across a loop.
    fun match(p: Place, previous: Double, ahead: Double): Match {
        val scale = 111195.0 * cos(Math.toRadians(p.lat))
        val index = offsets.binarySearch(max(0.0, previous - 60))
        var i = if (index < 0) max(0, -index-2) else index
        var best = Match(previous, Double.POSITIVE_INFINITY)
        while (i < points.lastIndex && offsets[i] <= previous + ahead) {
            val a = points[i]
            val b = points[i+1]
            val x = (a.lon-p.lon)*scale
            val y = (a.lat-p.lat)*111195
            val dx = (b.lon-a.lon)*scale
            val dy = (b.lat-a.lat)*111195
            val t = (-(x*dx+y*dy)/(dx*dx+dy*dy).coerceAtLeast(0.001)).coerceIn(0.0,1.0)
            val d = hypot(x+t*dx, y+t*dy)
            if (d < best.error) best = Match(offsets[i]+t*(offsets[i+1]-offsets[i]), d)
            i++
        }
        return best
    }
}

internal fun distanceLabel(m: Double) = if (m >= 1000) String.format(Locale.ITALY, "%.1f km", m/1000)
    else "${(m/5).roundToInt()*5} m"

internal fun durationLabel(seconds: Double): String {
    val mins = ceil(seconds/60).toInt().coerceAtLeast(1)
    return if (mins < 60) "$mins min" else "${mins/60} h ${mins%60} min"
}

private fun JSONArray.place(name: String = "") = Place(name, getDouble(1), getDouble(0))

internal fun parsePlaces(text: String): List<Place> {
    val list = JSONObject(text).getJSONArray("features")
    return List(list.length()) { i ->
        val feature = list.getJSONObject(i)
        val fields = feature.getJSONObject("properties")
        val address = listOf("street","housenumber").joinToString(" ") { fields.optString(it) }.trim()
        val name = listOf(fields.optString("name"), address, fields.optString("city"),
            fields.optString("state"), fields.optString("countrycode").takeIf { it.length == 2 }
                ?.let { Locale("",it).getDisplayCountry(Locale.ITALIAN) } ?: fields.optString("country").substringBefore("/")).filter { it.isNotBlank() }.distinct().joinToString(", ")
        val type = when (fields.optString("osm_type")) { "N" -> "node"; "W" -> "way"; "R" -> "relation"; else -> "" }
        val id = fields.optLong("osm_id")
        val kind = when (fields.optString("osm_value")) {
            "restaurant" -> "Ristorante"
            "pharmacy" -> "Farmacia"
            "supermarket" -> "Supermercato"
            "cafe" -> "Caffè"
            "fuel" -> "Distributore"
            "hotel" -> "Hotel"
            "parking" -> "Parcheggio"
            "charging_station" -> "Ricarica elettrica"
            "hospital" -> "Ospedale"
            "bar" -> "Bar"
            else -> when (fields.optString("osm_key")) {
                "shop" -> "Negozio"
                "tourism","amenity","leisure" -> "Luogo di interesse"
                else -> ""
            }
        }
        feature.getJSONObject("geometry").getJSONArray("coordinates").place(name.ifBlank { "Punto sulla mappa" })
            .copy(osm = if (type.isNotEmpty() && id>0) "$type/$id" else "", kind = kind)
    }.distinct()
}

internal data class Lane(val symbol: String, val valid: Boolean, val indications: List<String> = emptyList())

private fun maneuverLanes(step: JSONObject): List<Lane> {
    val lanes = step.optJSONArray("intersections")?.optJSONObject(0)?.optJSONArray("lanes") ?: return emptyList()
    if (lanes.length() !in 2..7) return emptyList()
    val result = (0 until lanes.length()).map { i ->
        val lane = lanes.optJSONObject(i) ?: return emptyList()
        val dirs = lane.optJSONArray("indications") ?: return emptyList()
        if (!lane.has("valid") || dirs.length() == 0) return emptyList()
        val indications = (0 until dirs.length()).map { dirs.optString(it) }
        val symbol = indications.map { indication ->
            when (indication) {
                "straight" -> "↑"
                "slight left" -> "↖"
                "slight right" -> "↗"
                "left","sharp left" -> "←"
                "right","sharp right" -> "→"
                "uturn" -> "↶"
                else -> "·"
            }
        }.distinct().joinToString("")
        Lane(symbol,lane.optBoolean("valid"),indications)
    }
    return result.takeIf { list -> list.any { it.valid } && list.any { !it.valid } } ?: emptyList()
}

// Share only a rounded map center on explicit request, never addresses or route geometry.
internal fun Route.trafficUrl(): String {
    val center = pointAt(meters / 2)
    val zoom = (ln(20_000_000.0*cos(Math.toRadians(center.lat)).coerceAtLeast(0.1) /
        meters.coerceAtLeast(1.0))/ln(2.0)).toInt().coerceIn(2,14)
    return String.format(Locale.US,"https://www.google.com/maps/@?api=1&map_action=map&center=%.2f%%2C%.2f&zoom=%d&layer=traffic",
        center.lat,center.lon,zoom)
}

// Travel angle around the roundabout, from the entry bearing to the bearing after the exit.
// Counter-clockwise when driving on the right, clockwise when driving on the left.
internal fun roundaboutAngle(entry: Int, exit: Int, leftDriving: Boolean): Int {
    val turn = if (leftDriving) exit - entry + 180 else entry - exit + 180
    return ((turn % 360) + 360) % 360
}

private fun instruction(step: JSONObject, at: Double, next: JSONObject? = null): Cue? {
    val maneuver = step.getJSONObject("maneuver")
    val type = maneuver.getString("type")
    val modifier = maneuver.optString("modifier")
    val leftDriving = step.optString("driving_side") == "left"
    val side = when {
        "right" in modifier -> " a destra"
        "left" in modifier -> " a sinistra"
        else -> ""
    }
    var icon = when {
        modifier == "uturn" -> "↶"
        "right" in modifier -> if ("slight" in modifier) "↗" else "→"
        "left" in modifier -> if ("slight" in modifier) "↖" else "←"
        else -> "↑"
    }
    val text = when {
        type in listOf("depart","arrive","new name","exit rotary","exit roundabout") -> return null
        type in listOf("roundabout","rotary","roundabout turn") -> {
            icon = "↻"
            val n = maneuver.optInt("exit")
            val ordinal = listOf("", "prima","seconda","terza","quarta","quinta","sesta","settima","ottava")
            when (n) {
                in 1..8 -> "Alla rotonda prendi la ${ordinal[n]} uscita"
                in 9..99 -> "Alla rotonda prendi l’uscita numero $n"
                else -> "Entra nella rotonda"
            }
        }
        modifier == "uturn" -> "Fai inversione dove consentito"
        type == "on ramp" -> "Prendi la rampa$side"
        type == "off ramp" -> "Prendi l’uscita$side"
        type == "merge" -> "Immettiti$side"
        type == "fork" -> if (side.isBlank()) "Prosegui dritto" else "Mantieniti$side"
        type == "continue" && modifier.startsWith("slight") -> return null
        modifier.startsWith("slight") -> "Tieni la" + side.removePrefix(" a")
        side.isNotEmpty() -> "Gira$side"
        else -> return null
    }
    val dest = step.optString("destinations").substringBefore(";").take(55)
    val street = step.optString("name").take(55)
    val extra = when {
        dest.isNotBlank() -> " verso $dest"
        street.isNotBlank() && icon != "↻" -> " su $street"
        else -> ""
    }
    val exit = if (icon == "↻") maneuver.optInt("exit").coerceAtLeast(0) else 0
    // The exit bearing is known only from an explicit exit step that follows the roundabout.
    val out = next?.optJSONObject("maneuver")?.takeIf {
        it.optString("type") in listOf("exit roundabout","exit rotary") && it.has("bearing_after")
    }
    val angle = if (exit > 0 && out != null && maneuver.has("bearing_before"))
        roundaboutAngle(maneuver.getInt("bearing_before"),out.getInt("bearing_after"),leftDriving).takeIf { it > 0 } ?: 360
        else 0
    return Cue(at, text + extra, icon, lanes = maneuverLanes(step), type = type, modifier = modifier,
        exit = exit, leftDriving = leftDriving, exitAngle = angle)
}

internal fun parseRoutes(text: String, via: Place? = null): List<Route> {
    val routes = JSONObject(text).optJSONArray("routes") ?: return emptyList()
    return buildList {
        for (r in 0 until min(3, routes.length())) {
            val legs = routes.getJSONObject(r).getJSONArray("legs")
            val path = mutableListOf<Place>()
            val offsets = mutableListOf<Double>()
            val cues = mutableListOf<Cue>()
            val sections = mutableListOf(Section(0.0,0.0))
            val labels = mutableListOf<String>()
            var distance = 0.0
            var time = 0.0
            var viaAt = 0.0
            var arrive: JSONObject? = null
            for (j in 0 until legs.length()) {
                if (j == 1) viaAt = distance
                val leg = legs.getJSONObject(j)
                labels += leg.optString("summary")
                val steps = leg.getJSONArray("steps")
                for (k in 0 until steps.length()) {
                    val step = steps.getJSONObject(k)
                    if (step.optJSONObject("maneuver")?.optString("type") == "arrive") arrive = step
                    instruction(step, distance, steps.optJSONObject(k+1))?.let { cues += it }
                    val coords = step.getJSONObject("geometry").getJSONArray("coordinates")
                    for (n in 0 until coords.length()) {
                        val p = coords.getJSONArray(n).place()
                        val prev = path.lastOrNull()
                        if (prev == p) continue
                        if (prev != null) distance += prev.distance(p)
                        path += p
                        offsets += distance
                    }
                    time += step.getDouble("duration")
                    sections += Section(distance,time)
                }
            }
            if (distance < 5 || path.size < 2) continue
            cues += Cue(distance,"Destinazione nelle vicinanze","⚑",true,type = "arrive",
                modifier = arrive?.optJSONObject("maneuver")?.optString("modifier").orEmpty(),
                leftDriving = arrive?.optString("driving_side") == "left")
            val title = if (via != null) "Via punto scelto" else labels.joinToString(" · ").ifBlank { "Itinerario ${r+1}" }
            add(Route(title,path,offsets,cues,sections,via,viaAt))
        }
    }.sortedBy { it.seconds }
}

internal fun routeTitle(routes: List<Route>, index: Int): String {
    val r = routes[index]
    return when {
        r.via != null -> "Con tappa"
        routes.size == 1 -> "Percorso in auto"
        r == routes.minByOrNull { it.seconds } -> "Più veloce"
        r.meters < routes.minByOrNull { it.seconds }!!.meters && r == routes.minByOrNull { it.meters } -> "Più breve"
        else -> "Alternativo"
    }
}

internal object Online {
    private val times = mutableMapOf<String,Long>()
    @Synchronized private fun reserve(host: String): Long {
        val now = System.nanoTime()/1_000_000
        val start = max(now, (times[host] ?: (now-2000)) + 1150)
        times[host] = start
        return start-now
    }
    private fun get(url: String, allowed: () -> Boolean = {true}): String {
        val endpoint = URL(url)
        val wait = reserve(endpoint.host)
        if (wait > 0) Thread.sleep(wait)
        check(allowed()) { "Servizio disattivato" }
        val connection = endpoint.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 18000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent","PiMapsNext/0.13.0 (github.com/Pirrotto/pimaps)")
            val code = connection.responseCode
            if (code == 429) throw IllegalStateException("Servizio occupato. Riprova più tardi")
            if (code == 400) throw IllegalStateException("Punto non raggiungibile. Scegli una strada vicina")
            if (code != 200) throw java.io.IOException()
            return connection.inputStream.bufferedReader().use { reader ->
                val buf = CharArray(8192)
                buildString {
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (length+n > 8_000_000) throw IllegalStateException("Percorso troppo lungo")
                        append(buf,0,n)
                    }
                }
            }
        } finally { connection.disconnect() }
    }

    fun details(id: String, allowed: () -> Boolean): JSONObject {
        require(id.matches(Regex("(node|way|relation)/[0-9]+")))
        val json = get("https://api.openstreetmap.org/api/0.6/$id.json",allowed)
        return JSONObject(json).getJSONArray("elements").getJSONObject(0).optJSONObject("tags") ?: JSONObject()
    }

    fun search(q: String, allowed: () -> Boolean = {true}) = parsePlaces(get("https://photon.komoot.io/api/?q=" +
        URLEncoder.encode(q,"UTF-8") + "&limit=7",allowed))

    fun route(start: Place, end: Place, via: Place?, allowed: () -> Boolean = {true}): List<Route> {
        val path = listOfNotNull(start,via,end).joinToString(";") { it.coords() }
        val options = "steps=true&overview=false&geometries=geojson&alternatives=" + (via == null)
        return parseRoutes(get("https://routing.openstreetmap.de/routed-car/route/v1/driving/$path?$options",allowed), via)
    }
}

// Rank a small set of search results by position along the remaining route.
internal fun Route.ahead(choices: List<Place>,progress: Double): List<Place> =
    choices.map { it to match(it,progress,meters-progress) }
        .filter { it.second.error <= 2000.0 && it.second.meters >= progress }
        .sortedBy { it.second.meters }.map { it.first }
