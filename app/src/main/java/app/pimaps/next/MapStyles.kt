package app.pimaps.next

import org.json.JSONArray
import org.json.JSONObject

internal enum class MapKind(val label: String) { ROAD("Standard"), PHOTO("Satellite"), RELIEF("Rilievo") }

// Add remote sources only on explicit selection. Android Auto keeps the road style.
internal fun phoneStyle(dark: Boolean, kind: MapKind): String {
    val photo = kind == MapKind.PHOTO
    val style = JSONObject(baseMap(dark || photo))
    val sources = style.getJSONObject("sources")
    val rows = JSONArray()
    fun add(json: String) { rows.put(JSONObject(json)) }
    fun raster(id: String, url: String, min: Int, max: Int, swiss: Boolean = false) {
        val source = JSONObject().put("type","raster").put("tileSize",256).put("minzoom",min)
            .put("maxzoom",max).put("tiles",JSONArray().put(url))
        if (swiss) source.put("bounds",JSONArray("[5.95,45.81,10.50,47.81]"))
        sources.put(id,source)
        add("""{"id":"$id","type":"raster","source":"$id","minzoom":$min,
            "paint":{"raster-opacity":0.95,"raster-fade-duration":180}}""")
    }
    val base = style.getJSONArray("layers")
    for (i in 0 until base.length()) {
        val layer = base.getJSONObject(i)
        val id = layer.getString("id")
        if (id == "buildings") when (kind) {
            MapKind.ROAD -> Unit
            MapKind.PHOTO -> {
                raster("earth","https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/BlueMarble_NextGeneration/default/GoogleMapsCompatible_Level8/{z}/{y}/{x}.jpeg",0,8)
                raster("swiss","https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/default/current/3857/{z}/{x}/{y}.jpeg",8,19,true)
            }
            MapKind.RELIEF -> {
                sources.put("terrain",JSONObject("""{"type":"raster-dem","tileSize":256,"encoding":"terrarium",
                    "maxzoom":15,"tiles":["https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"]}"""))
                add("""{"id":"relief","type":"hillshade","source":"terrain",
                    "paint":{"hillshade-exaggeration":0.52,"hillshade-shadow-color":"#091933","hillshade-highlight-color":"#FFF2D6"}}""")
            }
        }
        if (photo && layer.getString("type") == "line") {
            layer.getJSONObject("paint").put("line-opacity",if (id.endsWith("-edge")) .45 else .65)
        }
        if (id == "buildings" && photo) layer.getJSONObject("paint").put("fill-opacity",0.0)
        if (id == "small-roads") {
            add("""{"id":"pi-cycle","type":"line","source":"openmaptiles","source-layer":"transportation",
                "minzoom":12,"layout":{"visibility":"none","line-cap":"round"},
                "filter":["any",["==","subclass","cycleway"],["==","bicycle","designated"]],
                "paint":{"line-color":"#00AA83","line-width":3.4}}""")
            add("""{"id":"pi-transit","type":"line","source":"openmaptiles","source-layer":"transportation",
                "minzoom":9,"layout":{"visibility":"none"},
                "filter":["in","class","rail","transit"],"paint":{"line-color":"#B181FA","line-width":3}}""")
            add("""{"id":"pi-extrusion","type":"fill-extrusion","source":"openmaptiles","source-layer":"building",
                "minzoom":15,"layout":{"visibility":"none"},
                "paint":{"fill-extrusion-color":"${if (dark || photo) "#637A97" else "#D2C7BD"}",
                "fill-extrusion-opacity":0.75,"fill-extrusion-height":["coalesce",["get","render_height"],5]}}""")
        }
        rows.put(layer)
    }
    return style.put("layers",rows).toString()
}
