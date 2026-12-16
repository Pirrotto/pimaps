package app.pimaps.next

import android.os.SystemClock
import kotlinx.coroutines.*
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.*
import app.pimaps.next.EventLog.Event

internal data class Area(val center: Place, val rows: List<Place>, val complete: Boolean)
internal const val RESULTS = "pi-explore"

internal fun Style.prepareResults() {
    addSource(GeoJsonSource(RESULTS,FeatureCollection.fromFeatures(emptyArray<Feature>())))
    addLayer(SymbolLayer(RESULTS,RESULTS).withProperties(
        iconImage("{badge}"),iconSize(.44f),iconAllowOverlap(true),iconIgnorePlacement(true)))
}

private fun Style.mark(category: String, rows: List<Place>) {
    val features = rows.map { p ->
        Feature.fromGeometry(Point.fromLngLat(p.lon,p.lat)).apply {
            addStringProperty("name",p.name)
            addStringProperty("badge","pi-place-"+categories.keys.indexOf(category))
        }
    }
    getSourceAs<GeoJsonSource>(RESULTS)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

internal class ExploreMap(private val view: MapView, private val controller: () -> MapLibreMap?,
                          private val follow: () -> Boolean, private val detach: () -> Unit) {
    fun clear() { controller()?.style?.mark("",emptyList()) }

    suspend fun find(category: String, position: Place?, here: Boolean): Area? {
        val map = controller() ?: return null
        val style = map.style ?: return null
        val camera = map.cameraPosition
        val target = camera.target ?: return null
        val center = if (!here && position != null && follow()) position
            else Place("",target.latitude,target.longitude)
        val start = SystemClock.elapsedRealtime()
        detach()
        clear()
        val frame = CompletableDeferred<Unit>()
        val listener = MapView.OnDidFinishRenderingFrameListener { full,_,_ ->
            if (full) frame.complete(Unit)
        }
        // Wait for the new tiles, not a completed frame at the old zoom.
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(center.latLng(),camera.zoom.coerceIn(15.0,16.5)))
        view.addOnDidFinishRenderingFrameListener(listener)
        try {
            map.triggerRepaint()
            val loaded = withTimeoutOrNull(5500L) { frame.await() } != null
            if (controller() !== map || map.style !== style) return null
            val now = map.cameraPosition.target ?: return null
            if (center.distance(Place("",now.latitude,now.longitude)) > 100) return null
            var rows = style.nearby(category,center)
            // A cached frame can arrive while the new tiles are still being decoded.
            if (rows.isEmpty() && loaded) {
                delay(650)
                if (controller() !== map || map.style !== style) return null
                val latest = map.cameraPosition.target ?: return null
                if (center.distance(Place("",latest.latitude,latest.longitude)) > 100) return null
                rows = style.nearby(category,center)
            }
            style.mark(category,rows)
            Diagnostics.event(Event.AREA_COUNT,rows.size.toLong())
            Diagnostics.event(Event.AREA_MS,SystemClock.elapsedRealtime()-start)
            if (!loaded) Diagnostics.event(Event.AREA_INCOMPLETE)
            return Area(center,rows,loaded)
        } finally {
            view.removeOnDidFinishRenderingFrameListener(listener)
        }
    }
}
