package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LegacyTest : ItalianTexts() {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(parent: File, path: String, bytes: Int = 10) =
        File(parent, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun sample() = resource("legacy/My Places.kml")

    /** A sandbox with the old CoMaps data next to the files of the new PiMaps. */
    private fun sandbox(): Pair<File, File> {
        val files = tmp.newFolder("files")
        val external = tmp.newFolder("external")
        file(external, "251124/Switzerland_Zurich.mwm", 3000)
        file(external, "251124/World.mwm", 2000)
        file(external, "260310/Italy_Lombardy.mwm", 1000)
        file(external, "260310/Italy_Lombardy.mwm.ready", 5)
        file(external, "240101/readme.txt")          // version name, but no maps: not CoMaps maps
        file(external, "2512/Old.mwm")               // too short for a version name
        file(external, "maps-backup/Swiss.mwm")      // not a version name
        // PiMaps' own files must never be recognised.
        file(files, "mbgl-offline.db", 4000)
        file(files, "../shared_prefs/places.xml")
        file(files, "../no_backup/events.txt")
        file(files, "bookmarks/My Places.kml").writeText(sample())
        file(files, "bookmarks/Old.kmb")
        file(files, "bookmarks/Track.gpx")
        return files to external
    }

    @Test fun findsOnlyCoMapsMapFolders() {
        val (files, external) = sandbox()
        val found = legacyMapFolders(listOf(external, files, external))
        assertEquals(listOf("251124", "260310"), found.map { it.name }.sorted())
        assertEquals(6005L, folderBytes(found))
    }

    @Test fun pimapsFilesAreNeverAMapFolder() {
        val (files, _) = sandbox()
        assertTrue(legacyMapFolders(listOf(files, files.parentFile)).isEmpty())
    }

    @Test fun storagePathFromSettings() {
        val (files, external) = sandbox()
        assertNull(legacyStoragePath(files))
        File(files, "settings.ini").writeText("[Settings]\nStoragePath=${external.absolutePath}/\nUnits=0\n")
        assertEquals(external.absoluteFile.normalize(), legacyStoragePath(files)?.absoluteFile?.normalize())
        File(files, "settings.ini").writeText("StoragePath=/non/esiste\n")
        assertNull(legacyStoragePath(files))
    }

    @Test fun storagePathCountsOnlyInsideTheSandbox() {
        val (files, external) = sandbox()
        val inside = File(external, "maps").apply { mkdirs() }
        val outside = tmp.newFolder("shared")
        assertEquals(listOf(external, files, inside).map { it.canonicalFile },
            legacyRoots(listOf(external, files), inside))
        assertEquals(listOf(external, files).map { it.canonicalFile }, legacyRoots(listOf(external, files), outside))
        assertEquals(listOf(external.canonicalFile), legacyRoots(listOf(external, external), null))
    }

    @Test fun bookmarkFilesAreKmlAndKmz() {
        val (files, _) = sandbox()
        File(files, "bookmarks/Trip.kmz").writeBytes(ByteArray(10))
        assertEquals(listOf("My Places.kml", "Trip.kmz"), legacyBookmarkFiles(files).map { it.name })
    }

    @Test fun parsesThePointsOfAKml() {
        val points = parseKml(sample().byteInputStream())
        assertEquals(listOf("Casa", "Work", "Bäckerei & Café", ""), points.map { it.name })
        assertEquals(47.3473, points[0].lat, 1e-9)
        assertEquals(8.7166, points[0].lon, 1e-9)
        assertEquals(8.7201, points[2].lon, 1e-9)
    }

    @Test fun parsesAKmz() {
        val kmz = tmp.newFile("Trip.kmz")
        ZipOutputStream(kmz.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("images/pin.png")); zip.write(ByteArray(20)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("doc.kml")); zip.write(sample().toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("more.kml")); zip.write(sample().toByteArray()); zip.closeEntry()
        }
        assertEquals(8, parseBookmarkFile(kmz)?.size)
    }

    @Test fun brokenOrHostileFilesGiveNoPoints() {
        val broken = tmp.newFile("broken.kml").apply { writeText("<kml><Placemark><name>x</name>") }
        assertNull(parseBookmarkFile(broken))
        val entity = tmp.newFile("entity.kml").apply {
            writeText("""<?xml version="1.0"?><!DOCTYPE kml [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                <kml><Placemark><name>&x;</name><Point><coordinates>8,47</coordinates></Point></Placemark></kml>""")
        }
        assertTrue(parseBookmarkFile(entity).orEmpty().none { it.name.contains("root") })
    }

    @Test fun importPutsHomeAndWorkInPlaceAndTheRestInSaved() {
        val points = parseKml(sample().byteInputStream())
        val plan = importPlan(points, emptyMap())
        assertEquals(listOf("Casa", "Lavoro", "p:8.720100,47.350200", "p:8.600000,47.300000"), plan.keys.toList())
        assertEquals("Work", plan.getValue("Lavoro").name)
        assertEquals("Punto sulla mappa", plan.getValue("p:8.600000,47.300000").name)
    }

    @Test fun importKeepsExistingHomeAndSkipsDuplicates() {
        val points = parseKml(sample().byteInputStream())
        val home = Place("Casa mia", 47.0, 8.0)
        val already = Place("Panetteria", 47.3502, 8.7201)
        val plan = importPlan(points + points, mapOf("Casa" to home, "p:x" to already))
        assertEquals(listOf("p:8.716600,47.347300", "Lavoro", "p:8.600000,47.300000"), plan.keys.toList())
    }

    @Test fun sizes() {
        assertEquals("3,2 GB", sizeLabel(3_200_000_000))
        assertEquals("450 MB", sizeLabel(450_000_000))
        assertEquals("1 MB", sizeLabel(1000))
    }
}
