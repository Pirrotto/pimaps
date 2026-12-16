package app.pimaps.next

// Common MapLibre style. Both renderers request the same vector tiles and fonts.
private val dayMap by lazy { buildMapStyle(false) }
private val nightMap by lazy { buildMapStyle(true) }
internal fun baseMap(dark: Boolean) = if (dark) nightMap else dayMap

private fun buildMapStyle(night: Boolean): String {
    fun tone(light: String, dark: String) = if (night) dark else light
    val ground = tone("#F3EEE7","#192841")
    val water = tone("#ADD9EB","#103B54")
    val park = tone("#D3E4C6","#163940")
    val ink = tone("#353C45","#E3EAF4")
    val layers = mutableListOf("""{"id":"ground","type":"background","paint":{"background-color":"$ground"}}""")
    fun layer(id: String, type: String, source: String, zoom: Int, paint: String,
              filter: String = "", layout: String = "") {
        val rule = if (filter.isEmpty()) "" else ""","filter":$filter"""
        layers += """{"id":"$id","type":"$type","source":"openmaptiles","source-layer":"$source",
            "minzoom":$zoom,"paint":{$paint},"layout":{$layout}$rule}"""
    }
    fun classes(names: String) = """["in","class","${names.replace(" ","\",\"")}"]"""
    fun fill(id: String, source: String, color: String, z: Int, filter: String = "") =
        layer(id,"fill",source,z,""""fill-color":"$color"""",filter)
    fill("trees","landcover",park,5,classes("wood grass"))
    fill("parks","landuse",park,7,classes("park forest cemetery recreation_ground grass"))
    fill("water","water",water,0)
    layer("river","line","waterway",9,""""line-color":"$water","line-width":{"stops":[[9,0.5],[16,3]]}""")
    layer("buildings","fill","building",15,""""fill-color":"${tone("#D7CDC0","#38506B")}","fill-opacity":{"stops":[[15,0],[16,0.24],[19,0.52]]}""")
    layer("border","line","boundary",0,""""line-color":"${tone("#AAA1AA","#546983")}","line-width":1,"line-dasharray":[4,3]""","""["<=","admin_level",2]""")
    val minor = tone("#FFFFFF","#405674")
    val major = tone("#FFFFFF","#607EA1")
    val edge = tone("#D8CEC0","#142338")
    fun road(id: String, types: String, zoom: Int, width: Double, color: String) {
        fun line(name: String, tint: String, extra: Double) {
            val stops = """[[6,0.6],[12,${width*0.32+extra*0.45}],[15,${width+extra}],[18,${width*3+extra}],[21,${width*12+extra}]]"""
            layer(name,"line","transportation",zoom,
                """"line-color":"$tint","line-width":{"base":1.45,"stops":$stops}""",
                """["all",["==","${'$'}type","LineString"],${classes(types)}]""",
                """"line-cap":"round","line-join":"round"""")
        }
        if (width >= 3) line("$id-edge",edge,1.3)
        line(id,color,0.0)
    }
    road("path","path track",16,1.25,tone("#DDD3C7","#324961"))
    road("service","service",15,2.0,minor)
    road("local","minor residential living_street unclassified",12,3.4,minor)
    road("rail","rail transit",11,1.6,tone("#BDB7B3","#394C65"))
    road("collector","tertiary secondary",9,5.0,major)
    road("main","primary",7,6.0,major)
    road("express","trunk motorway",5,7.0,tone("#FFE0A3","#9CAEC1"))
    fun name(id: String, source: String, types: String, zoom: Int, size: Int, max: Int = 24) {
        val along = if (source == "transportation_name")
            ""","symbol-placement":"line","symbol-spacing":440,"text-max-angle":28""" else ""
        layer(id,"symbol",source,zoom,
            """"text-color":"$ink","text-halo-color":"$ground","text-halo-width":1.4""",
            classes(types),""""text-font":["Noto Sans Regular"],"text-field":"{name}","text-size":$size,"text-padding":10$along""")
        layers[layers.lastIndex] = layers.last().dropLast(1) + ""","maxzoom":$max}"""
    }
    name("small-roads","transportation_name","minor service residential",16,11)
    name("roads","transportation_name","primary secondary tertiary trunk motorway",12,12)
    name("village","place","village suburb",10,13,15)
    name("town","place","town",7,15,15)
    name("city","place","city",4,16,14)
    name("country","place","country",0,15,7)
    return """{"version":8,"sources":{"openmaptiles":{"type":"vector","url":"https://tiles.openfreemap.org/planet"}},
        "glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf","layers":[${layers.joinToString(",")}]}"""
}
