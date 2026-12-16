package app.pimaps.next

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextsTest {
    private val placeholder = Regex("%(\\d)\\$([-#+ 0,(]*\\d*(?:\\.\\d+)?)([a-zA-Z])")

    @After fun italianAgain() = useTexts("values-it", Locale.ITALY, "it")

    @Test fun bothLanguagesHaveTheSameKeysAndPlaceholders() {
        val en = resourceStrings("values")
        val it = resourceStrings("values-it")
        assertEquals(en.keys, it.keys)
        for (key in en.keys) {
            fun slots(s: String) = placeholder.findAll(s).map { it.groupValues[1] + it.groupValues[3] }.sorted().toList()
            assertEquals(key, slots(en.getValue(key)), slots(it.getValue(key)))
        }
    }

    @Test fun everyTextFormatsInBothLanguages() {
        for ((folder, locale) in listOf("values" to Locale.UK, "values-it" to Locale.ITALY)) {
            for ((key, value) in resourceStrings(folder)) {
                val args = placeholder.findAll(value).sortedBy { it.groupValues[1] }.map {
                    when (it.groupValues[3]) { "d" -> 7; "f" -> 1.5; else -> "x" }
                }.toList().toTypedArray()
                val text = String.format(locale, value, *args)
                assertTrue("$folder/$key", text.isNotBlank() && !text.contains('%'))
            }
        }
    }

    @Test fun englishGuidance() {
        useTexts("values", Locale.UK, "en")
        val route = parseRoutes(resource("osrm-via.json"), Place("Stop", LAT0 + 1000 / METRE, LON0)).single()
        assertEquals(listOf("Turn right onto Bahnhofstrasse", "At the roundabout, take the second exit",
            "Take the ramp on the right towards A53: Zürich, Rapperswil", "Merge left onto A53",
            "Take the exit on the right towards Zürich-Oerlikon", "Turn left onto Thurgauerstrasse", "Destination nearby"),
            route.cues.map { it.text })
        val guide = Guide(straightRoute(4000.0, listOf(Cue(3000.0, "Turn right", "→"))))
        val said = mutableListOf<String>()
        var m = 3.0
        var t = 10_000L
        while (m <= 2990.0) { guide.fix(along(m), t, 5f, 30.0).voice?.let { said += it }; m += 30.0; t += 1000 }
        assertEquals(listOf("In two kilometres, turn right", "In 500 metres, turn right", "Turn right"), said)
        assertEquals("1.5 km", distanceLabel(1500.0))
        assertEquals("1 h 5 min", durationLabel(3900.0))
    }

    @Test fun voiceFallbackOrder() {
        data class V(val lang: String, val online: Boolean, val name: String)
        val all = listOf(V("en", false, "en-off"), V("it", true, "it-on"), V("de", false, "de-off"), V("it", false, "it-off"))
        fun pick(voices: List<V>, phrases: String, phone: String) =
            Speech.choose(voices, { it.lang }, { it.online }, phrases, phone, Texts.phraseLanguages)
                ?.let { it.first.name to it.second }
        assertEquals("it-off" to "it", pick(all, "it", "it"))
        assertEquals("it-on" to "it", pick(all.filter { it.name != "it-off" }, "it", "it"))
        assertEquals("en-off" to "en", pick(all.filter { it.lang != "it" }, "it", "it"))
        // German phone: PiMaps has no German phrases, so English phrases with an English voice.
        assertEquals("en-off" to "en", pick(all, "en", "de"))
        // English phone without English voices: Italian phrases exist, Italian voice.
        assertEquals("it-off" to "it", pick(all.filter { it.lang != "en" }, "en", "it"))
        assertEquals(null, pick(listOf(V("de", false, "de-off")), "en", "de"))
    }
}
