package app.pimaps.next

import java.text.Normalizer
import java.util.Locale

private val marks = Regex("\\p{M}+")
private val spaces = Regex("[^\\p{L}\\p{N}]+")
private fun String.foldText() = Normalizer.normalize(lowercase(Locale.ROOT).replace("ß","ss"),Normalizer.Form.NFD)
    .replace(marks,"").replace(spaces," ").trim()

internal fun String.matchesSearch(query: String): Boolean {
    val line = foldText()
    return query.foldText().split(' ').all { it in line }
}

// Rank only the results already returned. Coordinates never enter the search request.
internal fun List<Place>.ranked(query: String,origin: Place?): List<Place> {
    val wanted = query.foldText()
    val words = wanted.split(" ")
    val numbers = words.filter { it.isNotEmpty() && it.first().isDigit() }
    fun score(place: Place): Int {
        val label = place.name.foldText()
        val tokens = label.split(" ")
        val civic = numbers.count { it in tokens }
        val lexical = words.count { word -> tokens.any { it.startsWith(word) } }
        return civic*25 + lexical*4 + when {
            place.name.substringBefore(",").foldText() == wanted -> 6
            label.startsWith(wanted) -> 3
            else -> 0
        }
    }
    return distinctBy { it.coords() }.sortedWith(compareByDescending<Place> { score(it) }
        .thenBy { origin?.distance(it) ?: 0.0 })
}

// Keep only the closest distinct coordinates, even for densely populated tiles.
internal fun Sequence<Place>.closestInArea(center: Place): List<Place> {
    val nearest = ArrayList<Pair<Double,Place>>(20)
    for (place in this) {
        val distance = center.distance(place)
        if (distance > 2000 || nearest.size == 20 && distance >= nearest.last().first) continue
        if (nearest.any { it.second.lat == place.lat && it.second.lon == place.lon }) continue
        if (nearest.size == 20) nearest.removeAt(19)
        val index = nearest.indexOfFirst { it.first > distance }
        nearest.add(if (index < 0) nearest.size else index,distance to place)
    }
    return nearest.map { it.second }
}
