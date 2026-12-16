package app.pimaps.next

import android.graphics.*
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.*

private data class Badge(val path: String, val tint: String, val zoom: Float)
private val badges = linkedMapOf(
    "Ristoranti" to Badge("M5 3V9Q8 13 11 9V3M8 3V21M18 21V3Q14 6 15 13H18","#E3730C",15f),
    "Caffè" to Badge("M3 7H17V13Q17 17 13 17H7Q3 17 3 13ZM17 8H19Q24 11 17 14M3 21H19M8 2V3M12 2V3","#BC6732",16f),
    "Benzina" to Badge("M3 21V4H14V21M2 21H15M4 11H13M14 13Q18 12 18 16V18Q21 21 21 17V8L18 5","#176EC2",14f),
    "Parcheggi" to Badge("M8 21V4H14C21 4 21 14 14 14H8","#256CE2",15f),
    "Supermercati" to Badge("M2 4H5L8 16H18L21 8H7M9 20H10M17 20H18","#287BEA",14f),
    "Farmacie" to Badge("M9 3H15V9H21V15H15V21H9V15H3V9H9Z","#048568",15f),
    "Verde" to Badge("M12 3L6 11H9L4 17H20L15 11H18ZM12 17V21","#038965",14f),
    "Stazione" to Badge("M6 3H18V17H6ZM6 11H18M9 14H9.2M15 14H15.2M9 17L6 21M15 17L18 21","#236EE3",13f)
)

internal fun badgeBitmap(key: String, foreground: Int? = null): Bitmap {
    val badge = badges.getValue(key)
    val image = createBitmap(72,72)
    image.density = android.util.DisplayMetrics.DENSITY_DEFAULT
    val canvas = Canvas(image)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (foreground == null) {
        paint.color = Color.WHITE
        canvas.drawCircle(36f,36f,36f,paint)
        paint.color = badge.tint.toColorInt()
        canvas.drawCircle(36f,36f,33f,paint)
        canvas.translate(12f,12f)
        canvas.scale(2f,2f)
    } else canvas.scale(3f,3f)
    paint.color = foreground ?: Color.WHITE
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2.2f
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    canvas.drawPath(PathParser.createPathFromPathData(badge.path),paint)
    return image
}

internal fun poiFilter(types: Set<String>): Expression {
    val tests = types.flatMap { kind ->
        listOf("class","subclass").map { Expression.eq(Expression.get(it),Expression.literal(kind)) }
    }
    return Expression.any(*tests.toTypedArray())
}

internal fun Style.addPlaces(dark: Boolean) {
    val kinds = categories + mapOf("Verde" to setOf("park","garden"), "Stazione" to setOf("station","railway_station"))
    badges.entries.forEachIndexed { i,(key,badge) ->
        val id = "pi-place-$i"
        addImage(id,badgeBitmap(key))
        val layer = SymbolLayer(id,"openmaptiles").withSourceLayer("poi")
            .withFilter(Expression.all(Expression.has("name"),poiFilter(kinds.getValue(key))))
            .withProperties(iconImage(id),iconSize(0.31f),iconPadding(14f),
                textField("{name}"),textFont(arrayOf("Noto Sans Regular")),textSize(12f),
                textAnchor("left"),textOffset(arrayOf(1.3f,0f)),textPadding(10f),textMaxWidth(9f),
                textColor(if (dark) "#FFFFFF" else "#1B232B"),
                textHaloColor(if (dark) "#16253A" else "#FAF7F2"),textHaloWidth(1.6f))
        layer.minZoom = badge.zoom
        addLayer(layer)
    }
}
