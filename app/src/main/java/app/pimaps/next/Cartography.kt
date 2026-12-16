package app.pimaps.next

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.toColorInt
import androidx.core.graphics.createBitmap
import android.graphics.Paint
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

internal fun Place.latLng() = LatLng(lat,lon)
private fun Place.geo() = Point.fromLngLat(lon, lat)
private val empty = FeatureCollection.fromFeatures(emptyArray<org.maplibre.geojson.Feature>())

internal fun Style.prepare(dark: Boolean) {
    addPlaces(dark)
    prepareResults()
    for (i in 0..3) {
        val name = "pi-route-$i"
        addSource(GeoJsonSource(name,empty))
        if (i == 3) addLayer(LineLayer("pi-border",name).withProperties(
            lineColor(if (dark) "#042A38" else "#FFFFFF"), lineWidth(10f), lineJoin("round"), lineCap("round")))
        addLayer(LineLayer(name,name).withProperties(
            lineColor(if (i == 3) (if (dark) "#36EAC0" else "#007D71") else (if (dark) "#B3AFF4" else "#8399AD")),
            lineWidth(if (i == 3) 6f else 4f),lineJoin("round"),lineCap("round")))
    }
    for (i in 0..2) addSource(GeoJsonSource("time-$i",empty))
    for (name in listOf("pi-via","pi-destination","pi-start")) {
        addSource(GeoJsonSource(name,empty))
        addLayer(CircleLayer(name,name).withProperties(circleRadius(8f),
            circleColor(when(name) { "pi-start" -> "#1876FB"; "pi-via" -> "#D87816"; else -> "#F45450" }),
            circleStrokeWidth(3f),circleStrokeColor("#FFFFFF")))
    }
}

internal fun Style.display(end: Place?, routes: List<Route>, chosen: Int, driving: Boolean, dark: Boolean) {
    for (i in 0..2) {
        val id = "time-$i"
        val source = getSourceAs<GeoJsonSource>(id) ?: continue
        val route = routes.getOrNull(i)
        if (driving || route == null) {
            source.setGeoJson(empty)
            continue
        }
        val fraction = listOf(0.50,0.30,0.70)[i]
        val pos = route.offsets.indexOfFirst { it >= route.meters * fraction }.coerceAtLeast(1)
        val a = route.points[pos-1]
        val b = route.points[pos]
        val t = (route.meters*fraction-route.offsets[pos-1]) /
            (route.offsets[pos]-route.offsets[pos-1]).coerceAtLeast(0.001)
        val badge = timeBadge(durationLabel(route.seconds),dark,i == chosen)
        addImage(id,badge)
        if (getLayer(id) == null) addLayer(SymbolLayer(id,id).withProperties(
            iconImage(id),iconAllowOverlap(true),iconIgnorePlacement(true),
            iconAnchor(if (i == 1) "top" else "bottom")))
        source.setGeoJson(Point.fromLngLat(a.lon+(b.lon-a.lon)*t,a.lat+(b.lat-a.lat)*t))
    }
    for (i in 0..3) {
        val src = getSourceAs<GeoJsonSource>("pi-route-$i") ?: return
        val route = when {
            i == 3 -> routes.getOrNull(chosen)
            i == chosen || driving -> null
            else -> routes.getOrNull(i)
        }
        if (route == null) src.setGeoJson(empty)
        else src.setGeoJson(LineString.fromLngLats(route.points.map { it.geo() }))
    }
    for ((id,place) in listOf("pi-start" to routes.getOrNull(chosen)?.points?.firstOrNull()?.takeUnless { driving },"pi-destination" to end,"pi-via" to routes.getOrNull(chosen)?.via)) {
        val src = getSourceAs<GeoJsonSource>(id) ?: continue
        if (place == null) src.setGeoJson(empty) else src.setGeoJson(place.geo())
    }
}

// A density-aware map symbol follows its route during pan, rotation and zoom.
private fun timeBadge(label: String, dark: Boolean, selected: Boolean): Bitmap {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 29f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    val width = paint.measureText(label).toInt()+46
    val image = createBitmap(width,80)
    image.density = 320
    val canvas = Canvas(image)
    val accent = (if (dark) "#47F3C3" else "#00695F").toColorInt()
    val text = (if (dark) "#FFFFFF" else "#153340").toColorInt()
    paint.color = if (selected) accent else ("#89A2B7").toColorInt()
    canvas.drawRoundRect(0f,7f,width.toFloat(),69f,30f,30f,paint)
    paint.color = (if (dark) "#202124" else "#FFFFFF").toColorInt()
    canvas.drawRoundRect(4f,11f,width-4f,65f,26f,26f,paint)
    paint.color = if (selected) accent else text
    canvas.drawText(label,width/2f,38f-(paint.ascent()+paint.descent())/2f,paint)
    return image
}

internal val categories = linkedMapOf(
    "Ristoranti" to setOf("restaurant","fast_food","food_court"),
    "Caffè" to setOf("cafe"),
    "Benzina" to setOf("fuel","charging_station"),
    "Parcheggi" to setOf("parking","parking_entrance"),
    "Supermercati" to setOf("supermarket","convenience"),
    "Farmacie" to setOf("pharmacy")
)

// Query currently loaded vector tiles only. Do not send the user's location for category searches.
internal fun Style.nearby(category: String, center: Place): List<Place> {
    val types = categories[category] ?: return emptyList()
    val source = getSourceAs<org.maplibre.android.style.sources.VectorSource>("openmaptiles") ?: return emptyList()
    // Filter in MapLibre before creating Java objects for a dense city tile.
    val filter = poiFilter(types)
    return source.querySourceFeatures(arrayOf("poi"),filter).asSequence().mapNotNull { feature ->
        val xy = feature.geometry() as? Point ?: return@mapNotNull null
        if (listOf("class","subclass").none { feature.hasProperty(it) && feature.getStringProperty(it) in types })
            return@mapNotNull null
        val label = if (feature.hasProperty("name")) feature.getStringProperty("name") else null
        Place(label.orEmpty().ifBlank { category },xy.latitude(),xy.longitude(),kind = category)
    }.closestInArea(center)
}

internal fun Style.showPlaces(enabled: Boolean) {
    for (layer in layers) if (layer is SymbolLayer && layer.sourceLayer == "poi") {
        layer.setProperties(visibility(if (enabled) "visible" else "none"))
    }
}

internal fun Style.applyPreferences(large: Boolean, buildings: Boolean) {
    getLayer("buildings")?.setProperties(visibility(if (buildings) "visible" else "none"))
    val sizes = mapOf("small-roads" to 11,"roads" to 12,"village" to 13,"town" to 15,"city" to 16,"country" to 15)
    for (layer in layers.filterIsInstance<SymbolLayer>()) {
        val normal = sizes[layer.id] ?: if (layer.sourceLayer == "poi") 12 else continue
        layer.setProperties(textSize(normal.toFloat() + if (large) 3f else 0f))
    }
}

internal fun Style.overlay(id: String, enabled: Boolean) {
    getLayer(id)?.setProperties(visibility(if (enabled) "visible" else "none"))
}
