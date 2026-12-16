package app.pimaps.next

import android.graphics.*
import androidx.core.graphics.withTranslation
import androidx.core.graphics.withSave
import android.location.Location
import android.os.SystemClock
import android.view.Surface
import androidx.car.app.*
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.*
import kotlin.math.*

internal class CarMap(private val ctx: CarContext,private val trip: Journey) : SurfaceCallback {
    private val icons = Vehicle.entries.map { ctx.getDrawable(it.icon) }
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var lastRoute: Route? = null
    private var lastGuide: Guide? = null
    private var task: MapSnapshotter? = null
    private var current: Location? = null
    private var center: Location? = null
    private var frame: MapSnapshot? = null
    private var night = false
    private var failed = 0L
    var overviewMode = false
    private var frameOverview = false
    private var frameBearing = 0f
    private var frameZoom = 0.0
    private var requestTime = 0L
    private var path = Path()
    private val behind = Path()
    private val measure = PathMeasure()
    private var routeLengths = FloatArray(0)
    private var stepSize = 1
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val safe = Rect()
    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val previous = current
        close()
        current = previous
        surface = container.surface
        width = container.width
        height = container.height
        update(current,true)
    }
    override fun onVisibleAreaChanged(visibleArea: Rect) { safe.set(visibleArea); draw() }
    override fun onSurfaceDestroyed(container: SurfaceContainer) { close() }
    fun close() {
        val pending = task
        task = null
        pending?.cancel()
        frame = null
        path = Path()
        measure.setPath(null,false)
        routeLengths = FloatArray(0)
        lastRoute = null
        lastGuide = null
        center = null
        current = null
        surface?.release()
        surface = null
        safe.setEmpty()
    }
    fun update(location: Location?,reset: Boolean) {
        current = location
        if (width <= 0 || height <= 0 || surface?.isValid != true) return
        if (trip.guide == null) overviewMode = false
        val overview = trip.route?.takeIf { overviewMode || trip.guide == null || location == null }
        val tracking = trip.guide != null && overview == null && location != null
        val now = SystemClock.elapsedRealtime()
        val speed = location?.velocity() ?: 0.0
        val bearing = if (!tracking) 0f else if (speed >= 2 && location.hasBearing() &&
            (!location.hasBearingAccuracy() || location.bearingAccuracyDegrees <= 35)) location.bearing else frameBearing
        val zoom = if (tracking) (driveZoom(speed,trip.update?.distance ?: 900.0)-0.55).coerceIn(14.0,16.7) else 14.8
        val changed = reset || night != ctx.isDarkMode || lastRoute !== trip.route || lastGuide !== trip.guide
        val differentRoute = lastRoute !== trip.route
        lastRoute = trip.route
        lastGuide = trip.guide
        if (changed) {
            val pending = task
            task = null
            pending?.cancel()
            if (differentRoute || !reset) frame = null
            failed = 0
        }
        draw()
        if (task != null || (failed != 0L && SystemClock.elapsedRealtime()-failed < 15000)) return
        if (frame != null && !changed && (overview != null) == frameOverview) {
            if (!tracking && (overview != null || location == null)) return
            val turned = abs((bearing-frameBearing+540f)%360f-180f)
            val moved = location?.let { center?.distanceTo(it) } ?: Float.MAX_VALUE
            val threshold = if (!tracking) 95.0 else (18.0 * 2.0.pow(16.0-zoom)).coerceIn(14.0,78.0)
            if (turned < 13 && abs(zoom-frameZoom) < .32 && moved < threshold) return
            if (now-requestTime < if (trip.eco) 2200 else 950) return
        }
        requestTime = now
        night = ctx.isDarkMode
        val extraX = if (tracking) width/10 else 0
        val extraY = if (tracking) height/4 else 0
        val opts = MapSnapshotter.Options(width+extraX*2,height+extraY*2)
            .withStyleBuilder(Style.Builder().fromJson(baseMap(night)))
            .withLogo(false).withAttribution(false)
        if (overview != null && overview.points.first().distance(overview.points.last()) > 5) {
            opts.withRegion(LatLngBounds.Builder().includes(overview.points.map { it.latLng() }).build())
                .withPadding(width/6,height/5,width/6,height/5)
        } else {
            val p = location?.place() ?: trip.route?.points?.firstOrNull() ?: trip.destination
            opts.withCameraPosition(CameraPosition.Builder().target(p?.latLng() ?: LatLng(47.37,8.54))
                .bearing(bearing.toDouble()).zoom(if (p == null) 8.0 else zoom).build())
        }
        val snap = MapSnapshotter(ctx,opts)
        task = snap
        snap.start({ image ->
            if (task === snap) {
                frame = image
                frameOverview = overview != null
                frameBearing = bearing
                frameZoom = zoom
                center = location
                task = null
                path = Path()
                val points = trip.route?.points.orEmpty()
                val stride = max(1,points.size/4500)
                stepSize = stride
                routeLengths = FloatArray((points.size+stride-1)/stride+1)
                var previous: PointF? = null
                var length = 0f
                for (i in points.indices step stride) {
                    val pt = image.pixelForLatLng(points[i].latLng())
                    previous?.let { length += hypot(pt.x-it.x,pt.y-it.y) }
                    previous = pt
                    routeLengths[i/stride] = length
                    if (i == 0) path.moveTo(pt.x,pt.y) else path.lineTo(pt.x,pt.y)
                }
                points.lastOrNull()?.let { val p = image.pixelForLatLng(it.latLng()); path.lineTo(p.x,p.y) }
                measure.setPath(path,false)
                routeLengths[routeLengths.lastIndex] = measure.length
                draw()
            }
        }, {
            if (task === snap) {
                task = null
                failed = SystemClock.elapsedRealtime()
                Diagnostics.event(EventLog.Event.CAR_MAP_ERROR)
                draw()
            }
        })
    }
    private fun draw() {
        val screen = surface?.takeIf { it.isValid } ?: return
        val canvas = runCatching { screen.lockCanvas(null) }.getOrNull() ?: return
        try {
            canvas.drawColor(Color.rgb(16,38,55))
            val image = frame
            val u = (width/800f).coerceIn(1f,2.5f)
            if (image != null) {
                canvas.withSave {
                    val anchor = current?.let { image.pixelForLatLng(it.place().latLng()) }
                    if (anchor != null && !frameOverview && trip.guide != null) {
                        val x = (width*.56f-anchor.x).coerceIn(min(0f,width-image.bitmap.width.toFloat()),0f)
                        val y = (height*.64f-anchor.y).coerceIn(min(0f,height-image.bitmap.height.toFloat()),0f)
                        canvas.translate(x,y)
                    }
                    canvas.drawBitmap(image.bitmap,0f,0f,null)
                    pen.style = Paint.Style.STROKE
                    pen.strokeJoin = Paint.Join.ROUND
                    pen.strokeCap = Paint.Cap.ROUND
                    pen.strokeWidth = 11*u
                    pen.color = if (night) Color.BLACK else Color.WHITE
                    canvas.drawPath(path,pen)
                    pen.strokeWidth = 7*u
                    pen.color = if (night) Color.rgb(54,234,192) else Color.rgb(0,119,108)
                    canvas.drawPath(path,pen)
                    val progress = trip.estimate?.meters ?: trip.guide?.progress
                    val route = lastRoute
                    if (route != null && progress != null && routeLengths.size >= 2) {
                        val idx = route.offsets.binarySearch(progress).let { if (it < 0) -it-2 else it }.coerceAtLeast(0)
                        val slot = (idx/stepSize).coerceAtMost(routeLengths.lastIndex-1)
                        val start = route.offsets[slot*stepSize]
                        val end = route.offsets[min(route.offsets.lastIndex,(slot+1)*stepSize)]
                        val t = ((progress-start)/max(.01,end-start)).coerceIn(0.0,1.0).toFloat()
                        behind.rewind()
                        measure.getSegment(0f,routeLengths[slot]+t*(routeLengths[slot+1]-routeLengths[slot]),behind,true)
                        pen.color = Color.rgb(118,139,158)
                        canvas.drawPath(behind,pen)
                    }
                    pen.style = Paint.Style.FILL
                    fun mark(p: Place,color: Int) {
                        val pos = image.pixelForLatLng(p.latLng())
                        pen.color = Color.WHITE
                        canvas.drawCircle(pos.x,pos.y,12*u,pen)
                        pen.color = color
                        canvas.drawCircle(pos.x,pos.y,9*u,pen)
                    }
                    trip.destination?.let { mark(it,Color.rgb(243,77,69)) }
                    current?.let { fix ->
                        val pos = image.pixelForLatLng(fix.place().latLng())
                        val radius = (28*u).toInt()
                        canvas.withTranslation(pos.x,pos.y) {
                            if (fix.hasBearing() && fix.speed > 1.5f) rotate(fix.bearing-frameBearing)
                            icons[trip.vehicle]?.apply {
                                setBounds(-radius,-radius,radius,radius)
                                draw(canvas)
                            }
                        }
                    }
                }
            }
            pen.style = Paint.Style.FILL
            val now = SystemClock.elapsedRealtime()
            val measured = trip.wheelSpeed(now) ?: current?.takeIf { it.trusted() }?.velocity()
            if (measured != null && trip.guide != null && !trip.paused && !frameOverview && image != null && height >= 260) {
                val speed = "${(measured*3.6).roundToInt()} km/h"
                pen.textSize = 17*u
                pen.isFakeBoldText = true
                val right = (if (safe.isEmpty) width else safe.right)-12*u
                val bottom = (if (safe.isEmpty) height else safe.bottom)-35*u
                val left = right-pen.measureText(speed)-24*u
                if (left > width*.66f && bottom > height*.5f) {
                    pen.color = if (night) Color.rgb(38,39,41) else Color.WHITE
                    canvas.drawRoundRect(left,bottom-36*u,right,bottom,16*u,16*u,pen)
                    pen.color = if (night) Color.WHITE else Color.rgb(38,39,41)
                    canvas.drawText(speed,left+12*u,bottom-12*u,pen)
                }
                pen.isFakeBoldText = false
            }
            pen.textSize = 13*u
            val label = if (image != null) "© OpenMapTiles.org · © OpenStreetMap"
                else if (failed == 0L) "Carico la mappa…" else "Mappa non disponibile"
            val right = if (safe.isEmpty) width else safe.right
            if (pen.measureText(label) > right-20*u) pen.textSize *= (right-20*u).coerceAtLeast(1f)/pen.measureText(label)
            val x = max(0f,right-pen.measureText(label)-10*u)
            val y = (if (safe.isEmpty) height else safe.bottom)-8*u
            val lightText = night || image == null
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 2.5f*u
            pen.color = if (lightText) Color.BLACK else Color.WHITE
            canvas.drawText(label,x,y,pen)
            pen.style = Paint.Style.FILL
            pen.color = if (lightText) Color.WHITE else Color.BLACK
            canvas.drawText(label,x,y,pen)
        } finally { runCatching { screen.unlockCanvasAndPost(canvas) } }
    }
}
