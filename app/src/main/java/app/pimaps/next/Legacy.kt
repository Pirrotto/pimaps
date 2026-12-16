package app.pimaps.next

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

// Data left by the old PiMaps (CoMaps fork) in the same app sandbox. Only CoMaps paths are
// recognised; PiMaps' own files (preferences, MapLibre cache, diagnostics) are never touched.
//  - Home and Work: preferences "pimaps_places" (home_set, home_lat, home_lon as raw double bits,
//    home_name; the same with work_). The old app kept them there, not among the bookmarks.
//  - bookmarks: <files>/bookmarks/*.kml and *.kmz
//  - offline maps: folders named after the data version (6 to 8 digits) that contain .mwm files,
//    in the app's external folders, in <files> or in the StoragePath of <files>/settings.ini

private val versionFolder = Regex("[0-9]{6,8}")

/** CoMaps map folders under [roots]: a version-number name and at least one .mwm file inside. */
internal fun legacyMapFolders(roots: List<File>): List<File> = roots.distinctBy { it.absoluteFile.normalize() }
    .flatMap { root -> root.listFiles().orEmpty().filter { it.isDirectory && versionFolder.matches(it.name) } }
    .filter { folder -> folder.walkTopDown().maxDepth(2).any { it.isFile && it.name.endsWith(".mwm", ignoreCase = true) } }
    .distinctBy { it.absoluteFile.normalize() }

internal fun folderBytes(folders: List<File>): Long =
    folders.sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

/** Map storage chosen in CoMaps, from "StoragePath=…" in settings.ini, if it is a readable folder. */
internal fun legacyStoragePath(filesDir: File): File? = runCatching {
    File(filesDir, "settings.ini").takeIf { it.isFile && it.length() < 256_000 }?.readLines()
        ?.firstNotNullOfOrNull { line -> line.substringAfter("StoragePath=", "").trim().takeIf { it.isNotEmpty() } }
        ?.let(::File)?.takeIf { it.isDirectory }
}.getOrNull()

/** Folders to search: the app's own folders, plus StoragePath only when it lies inside one of them
 *  (CoMaps could also store maps elsewhere; PiMaps never deletes outside its sandbox). */
internal fun legacyRoots(sandbox: List<File>, storagePath: File?): List<File> {
    val own = sandbox.map { it.canonicalFile }
    val extra = storagePath?.canonicalFile?.takeIf { path -> own.any { path.path.startsWith(it.path + File.separator) || path == it } }
    return (own + listOfNotNull(extra)).distinct()
}

internal fun legacyBookmarkFiles(filesDir: File): List<File> =
    File(filesDir, "bookmarks").listFiles().orEmpty()
        .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("kml", "kmz") && it.length() < 20_000_000 }
        .sortedBy { it.name }

/** Points of a KML document: name and coordinates of each Placemark with a Point. Tracks are skipped. */
internal fun parseKml(input: InputStream): List<Place> {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
        // No document type declarations: KML files never need them and they could expand entities.
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
    }
    val doc = factory.newDocumentBuilder().parse(input)
    val marks = doc.getElementsByTagNameNS("*", "Placemark")
    return (0 until marks.length).mapNotNull { i ->
        val mark = marks.item(i) as Element
        val point = mark.getElementsByTagNameNS("*", "Point").item(0) as? Element ?: return@mapNotNull null
        val coords = point.getElementsByTagNameNS("*", "coordinates").item(0)?.textContent?.trim()
            ?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() } ?: return@mapNotNull null
        if (coords.size < 2) return@mapNotNull null
        val plain = (0 until mark.childNodes.length).map { mark.childNodes.item(it) }
            .firstOrNull { it is Element && it.localName == "name" }?.textContent?.trim().orEmpty()
        runCatching { Place(plain.ifEmpty { extendedName(mark) }.take(120), coords[1], coords[0]) }.getOrNull()
    }
}

// The bookmark app also writes the name in ExtendedData: <mwm:name><mwm:lang code="default">…</mwm:lang></mwm:name>.
private fun extendedName(mark: Element): String {
    val extended = mark.getElementsByTagNameNS("*", "ExtendedData").item(0) as? Element ?: return ""
    val names = extended.getElementsByTagNameNS("*", "name")
    for (i in 0 until names.length) {
        val langs = (names.item(i) as Element).getElementsByTagNameNS("*", "lang")
        val all = (0 until langs.length).map { langs.item(it) as Element }
        val chosen = all.firstOrNull { it.getAttribute("code") == "default" } ?: all.firstOrNull()
        chosen?.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return ""
}

/** Home and Work saved by the old app in its preferences, as read from SharedPreferences.getAll(). */
internal fun legacyHomeWork(values: Map<String, *>): Map<String, Place> = buildMap {
    for ((type, role) in listOf("home" to "Casa", "work" to "Lavoro")) {
        if (values["${type}_set"] != true) continue
        val lat = (values["${type}_lat"] as? Long)?.let(java.lang.Double::longBitsToDouble) ?: continue
        val lon = (values["${type}_lon"] as? Long)?.let(java.lang.Double::longBitsToDouble) ?: continue
        val name = (values["${type}_name"] as? String).orEmpty().trim()
        runCatching { Place(name.ifEmpty { role }.take(120), lat, lon) }.getOrNull()?.let { put(role, it) }
    }
}

private val homeWords = setOf("casa", "home", "maison")
private val workWords = setOf("lavoro", "work", "ufficio", "office", "buro", "arbeit", "travail")

/** "Casa" or "Lavoro" when the name holds one of the words as a whole word (case and accents
 *  ignored), and not words of both kinds. */
internal fun roleOf(name: String): String? {
    val plain = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    val words = plain.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
    val home = words.any { it in homeWords }
    val work = words.any { it in workWords }
    return when {
        home && !work -> "Casa"
        work && !home -> "Lavoro"
        else -> null
    }
}

/** KML, or KMZ (a zip with one or more .kml inside). Null when the file cannot be read. */
internal fun parseBookmarkFile(file: File): List<Place>? = runCatching {
    if (file.extension.equals("kmz", ignoreCase = true)) {
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            buildList {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".kml", ignoreCase = true)) addAll(parseKml(NoClose(zip)))
                }
            }
        }
    } else file.inputStream().buffered().use(::parseKml)
}.getOrNull()

// The XML parser closes its stream: keep the zip open for the next entry.
private class NoClose(private val zip: ZipInputStream) : InputStream() {
    override fun read() = zip.read()
    override fun read(b: ByteArray, off: Int, len: Int) = zip.read(b, off, len)
    override fun close() = Unit
}

/**
 * New saved places. Home and Work of the old app ([fixed]) take Casa and Lavoro when still free. A
 * bookmark becomes Casa or Lavoro only if it is the single candidate for that role (see roleOf) and
 * the role is free; otherwise it goes to Salvati. Places already saved are not repeated.
 */
internal fun importPlan(bookmarks: List<Place>, existing: Map<String, Place>,
    fixed: Map<String, Place> = emptyMap()): Map<String, Place> {
    val plan = linkedMapOf<String, Place>()
    val known = existing.values.map { it.coords() }.toMutableSet()
    for ((role, p) in fixed) {
        if (role in existing || !known.add(p.coords())) continue
        plan[role] = p
    }
    val fresh = bookmarks.filter { known.add(it.coords()) }
    val candidates = fresh.groupBy { roleOf(it.name) }
    for (p in fresh) {
        val role = roleOf(p.name)
        val single = role != null && candidates[role]?.size == 1
        val key = if (single && role !in existing && role !in plan) role!! else "p:" + p.coords()
        plan[key] = p.copy(name = p.name.ifBlank { res(R.string.place_point) })
    }
    return plan
}

internal fun sizeLabel(bytes: Long): String =
    if (bytes >= 1_000_000_000) res(R.string.size_gb, bytes / 1e9) else res(R.string.size_mb, (bytes / 1_000_000).coerceAtLeast(1).toInt())

/** First start after the update: import bookmarks once, then offer to delete the old maps. */
internal class Legacy(private val context: Context, private val trip: Journey) {
    private val prefs = context.getSharedPreferences("migration", 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Places of the old app (Home, Work and bookmark points), from the last reading. */
    var foundPlaces by mutableIntStateOf(prefs.getInt("placemarks", 0) + prefs.getInt("homework", 0))
        private set
    var importing by mutableStateOf(false)
        private set

    /** Bookmarks imported and not yet announced (kept until the phone screen shows it). */
    var imported by mutableStateOf(prefs.getInt("announce", 0).takeIf { it > 0 })
        private set
    // The folders measured for the question: Elimina deletes these and only these.
    private var found: List<File> = emptyList()
    /** Old maps still on the phone, in bytes (0 when none). */
    var mapBytes by mutableLongStateOf(0L)
        private set
    /** The deletion question is on screen. */
    var asking by mutableStateOf(false)
    var deleting by mutableStateOf(false)
        private set

    private fun roots(): List<File> = legacyRoots(
        context.getExternalFilesDirs(null).filterNotNull() + context.filesDir, legacyStoragePath(context.filesDir))

    // 2: also Home and Work from the old preferences (0.16.0). An older value imports again; places
    // already saved are skipped, so nothing is duplicated.
    private val importVersion = 2

    fun start() = scope.launch {
        if (prefs.getInt("version", if (prefs.getBoolean("imported", false)) 1 else 0) < importVersion) runImport()
        logCounts()
        refresh(ask = !prefs.getBoolean("asked", false))
    }

    /** Settings > Dati della versione precedente > Importa di nuovo i luoghi. */
    fun reimport(done: (Int) -> Unit) {
        if (importing) return
        scope.launch { done(runImport()) }
    }

    private suspend fun runImport(): Int {
        importing = true
        try {
            val files = withContext(Dispatchers.IO) { legacyBookmarkFiles(context.filesDir) }
            val parsed = withContext(Dispatchers.IO) { files.map(::parseBookmarkFile) }
            val points = parsed.filterNotNull().flatten()
            val fixed = legacyHomeWork(context.getSharedPreferences("pimaps_places", 0).all)
            val plan = importPlan(points, trip.saved, fixed)
            plan.forEach { (key, place) -> trip.save(key, place) }
            val count = (imported ?: 0) + plan.size
            val unreadable = parsed.count { it == null }
            // A file that could not be read is tried again at the next start.
            prefs.edit {
                putInt("version", if (unreadable == 0) importVersion else 1)
                putBoolean("imported", unreadable == 0)
                putInt("announce", count)
                putInt("files", files.size)
                putInt("placemarks", points.size)
                putInt("homework", fixed.size)
                putInt("bookmarks", plan.size)
                putInt("roles", plan.keys.count { it == "Casa" || it == "Lavoro" })
                putInt("unreadable", unreadable)
                putBoolean("logged", false)
            }
            foundPlaces = points.size + fixed.size
            if (count > 0) imported = count
            logCounts()
            return plan.size
        } finally {
            importing = false
        }
    }

    /** Counts only, never names or coordinates. Written once, as soon as diagnostics are on. */
    fun logCounts() {
        if (!Diagnostics.enabled || prefs.getBoolean("logged", false) || !prefs.contains("files")) return
        Diagnostics.event(EventLog.Event.LEGACY_FILES, prefs.getInt("files", 0).toLong())
        Diagnostics.event(EventLog.Event.LEGACY_PLACEMARKS, prefs.getInt("placemarks", 0).toLong())
        Diagnostics.event(EventLog.Event.LEGACY_HOMEWORK, prefs.getInt("homework", 0).toLong())
        Diagnostics.event(EventLog.Event.LEGACY_BOOKMARKS, prefs.getInt("bookmarks", 0).toLong())
        Diagnostics.event(EventLog.Event.LEGACY_ROLES, prefs.getInt("roles", 0).toLong())
        Diagnostics.event(EventLog.Event.LEGACY_UNREADABLE, prefs.getInt("unreadable", 0).toLong())
        prefs.edit { putBoolean("logged", true) }
    }

    suspend fun refresh(ask: Boolean = false) {
        val folders = withContext(Dispatchers.IO) { legacyMapFolders(roots()) }
        found = folders
        mapBytes = withContext(Dispatchers.IO) { folderBytes(folders) }
        if (mapBytes > 0) Diagnostics.event(EventLog.Event.LEGACY_MAPS_MB, mapBytes / 1_000_000)
        if (ask && mapBytes > 0) asking = true
    }

    fun shown() {
        imported = null
        prefs.edit { putInt("announce", 0) }
    }

    fun later() {
        asking = false
        prefs.edit { putBoolean("asked", true) }
    }

    /** Only after the tap on Elimina. Deletes the CoMaps map folders and nothing else. */
    fun delete(done: (freed: Long, complete: Boolean) -> Unit) {
        if (deleting) return
        asking = false
        deleting = true
        prefs.edit { putBoolean("asked", true) }
        scope.launch {
            val before = mapBytes
            val measured = found
            val complete = withContext(Dispatchers.IO) {
                // Delete the folders shown in the question, if they are still CoMaps map folders.
                val still = legacyMapFolders(roots()).map { it.canonicalFile }.toSet()
                measured.filter { it.canonicalFile in still }.map { it.deleteRecursively() }.all { it }
            }
            refresh()
            deleting = false
            val freed = (before - mapBytes).coerceAtLeast(0)
            Diagnostics.event(EventLog.Event.LEGACY_DELETED_MB, freed / 1_000_000)
            done(freed, complete)
        }
    }
}
