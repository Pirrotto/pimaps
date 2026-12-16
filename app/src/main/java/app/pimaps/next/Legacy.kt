package app.pimaps.next

import android.content.Context
import androidx.compose.runtime.getValue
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
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

// Data left by the old PiMaps (CoMaps fork) in the same app sandbox. Only CoMaps paths are
// recognised; PiMaps' own files (preferences, MapLibre cache, diagnostics) are never touched.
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
        val name = (0 until mark.childNodes.length).map { mark.childNodes.item(it) }
            .firstOrNull { it is Element && it.localName == "name" }?.textContent?.trim().orEmpty()
        runCatching { Place(name.take(120), coords[1], coords[0]) }.getOrNull()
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
 * New saved places from the old bookmarks. "Casa"/"Home" and "Lavoro"/"Work"/"Ufficio" become Casa and
 * Lavoro when those are still free; the others go to Salvati. Places already saved are not repeated.
 */
internal fun importPlan(bookmarks: List<Place>, existing: Map<String, Place>): Map<String, Place> {
    val plan = linkedMapOf<String, Place>()
    val known = existing.values.map { it.coords() }.toMutableSet()
    for (p in bookmarks) {
        if (!known.add(p.coords())) continue
        val role = when (p.name.trim().lowercase(Locale.ROOT)) {
            "casa", "home" -> "Casa"
            "lavoro", "work", "ufficio", "office" -> "Lavoro"
            else -> null
        }
        val key = if (role != null && role !in existing && role !in plan) role else "p:" + p.coords()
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

    fun start() = scope.launch {
        if (!prefs.getBoolean("imported", false)) {
            val files = withContext(Dispatchers.IO) { legacyBookmarkFiles(context.filesDir) }
            val parsed = withContext(Dispatchers.IO) { files.map(::parseBookmarkFile) }
            val plan = importPlan(parsed.filterNotNull().flatten(), trip.saved)
            plan.forEach { (key, place) -> trip.save(key, place) }
            // A file that could not be read is tried again at the next start; duplicates are skipped.
            val count = (imported ?: 0) + plan.size
            prefs.edit {
                putBoolean("imported", parsed.none { it == null })
                putInt("announce", count)
            }
            Diagnostics.event(EventLog.Event.LEGACY_BOOKMARKS, plan.size.toLong())
            if (count > 0) imported = count
        }
        refresh(ask = !prefs.getBoolean("asked", false))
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
