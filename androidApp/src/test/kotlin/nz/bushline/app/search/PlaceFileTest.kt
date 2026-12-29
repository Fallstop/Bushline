package nz.bushline.app.search

import nz.bushline.app.download.DurableFiles
import nz.bushline.shared.geo.LatLon
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.panels.placeName
import nz.bushline.shared.search.Gazetteer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class PlaceFileTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "names.gz")
    private val centre = LatLon(-40.0, 175.0)

    private fun catalog(n: Int): PlaceCatalog {
        val rows = (1..n).joinToString(",") { i ->
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[175.0,-40.0]},"properties":{"name":"Te Wāhi $i","type":"Locality","geom":"point"}}"""
        }
        val bytes = """{"type":"FeatureCollection","features":[$rows]}""".encodeToByteArray()
        return PlaceCatalog("one", "Source", Gazetteer.build(bytes, n))
    }

    @Test fun bulkReadHandlesAnIncompleteFinalBlockAndRejectsTruncation() {
        val db = PlaceFile(file)
        assertNull(db.load())
        assertNull(db.revision())
        val original = catalog(3281)
        db.save(original)
        assertEquals("one", db.revision())
        val read = db.load()!!
        assertEquals(3281, read.index.size)
        assertEquals("Te Wāhi 3281", read.index.search("te wahi 3281", centre).single().place.name)
        assertEquals(original.revision, read.revision)
        assertEquals(original.attribution, read.attribution)
        val all = file.readBytes()
        file.writeBytes(all.copyOf(all.size - 2))
        assertThrows(IOException::class.java) { db.load() }
        all[all.lastIndex - 6] = (all[all.lastIndex - 6].toInt() xor 1).toByte()
        file.writeBytes(all)
        assertThrows(IOException::class.java) { db.load() }
    }

    @Test fun namesKeptUnderOlderSearchRulesGetNewKeysWithoutANetwork() {
        DataOutputStream(GZIPOutputStream(file.outputStream())).use { out ->
            fun text(s: String) = s.encodeToByteArray().let { out.writeInt(it.size); out.write(it) }
            out.writeInt(1)
            text("one"); text("Source")
            out.writeInt(2)
            for (cell in listOf(-40_000_000, 175_000_000, 0, 0, 0, -41_000_000, 175_000_000, 20, 21, 0)) out.writeInt(cell)
            text("Mt Alford\tOld AlfordMount Tasman")
            text("mt alford\told alford\tmount tasman\t")
            out.writeInt(1)
            text("Hill\t\tpoint\t1")
        }
        assertEquals("one", PlaceFile(file).revision())
        repeat(2) {
            val read = PlaceFile(file).load()!!
            assertEquals("one", read.revision)
            assertEquals("Mt Alford", read.index.search("mount alford", centre).single().place.name)
            assertEquals("Old Alford", read.index.search("old alford", centre).single().place.matchedAlias)
            assertEquals("Mount Tasman", read.index.search("mt tasman", centre).single().place.name)
            assertEquals(2, DataInputStream(GZIPInputStream(file.inputStream())).use { it.readInt() })
        }
    }

    @Test fun interruptedReplaceKeepsThePreviousNamesAvailable() {
        val old = catalog(2)
        PlaceFile(file).save(old)
        val failing = PlaceFile(file, object : DurableFiles() {
            override fun move(source: File, target: File) { throw IOException("no room") }
        })
        assertThrows(IOException::class.java) { failing.save(PlaceCatalog("two", "New", old.index)) }
        assertEquals("one", PlaceFile(file).load()!!.revision)
    }

    @Test fun placesAreSearchableAndNeverAppearInHutOrTrackFilters() {
        val data = catalog(3)
        val index = MapSearch(null, null)
        val hits = index.find("Te wahi", centre, SearchScope.All, data, pointsOnly = true)
        assertEquals(3, hits.size)
        assertEquals(1, index.find("wahi", centre, SearchScope.Places, data, limit = 1).size)
        assertTrue(index.find("wahi", centre, SearchScope.Tracks, data).isEmpty())
        assertTrue(index.find("te", centre, SearchScope.Huts, data).isEmpty())
        assertEquals(3, index.find("", centre, SearchScope.All, data).size)
        assertEquals(3, index.find("", centre, SearchScope.Places, data).size)
        assertTrue(index.find("", LatLon(-41.0, 175.0), SearchScope.All, data).isEmpty())
        assertTrue(index.find("", centre, SearchScope.Huts, data).isEmpty())
    }

    @Test fun mappedNamesFillUnlabelledRoutesAndPinsWithoutMovingThePoint() {
        val data = catalog(1)
        val end = LatLon(-40.003, 175.0)
        val start = LatLon(-40.03, 175.0)
        assertEquals("Near Te Wāhi 1", placeName(end, null, data.index))
        assertEquals("Camp to Te Wāhi 1", PlanMath.autoName(listOf(start, end), null, 1, mapOf(0 to "Camp"), data.index))
        assertEquals("Camp to Hut", PlanMath.autoName(listOf(start, end), null, 1, mapOf(0 to "Camp", 1 to "Hut"), data.index))
        assertTrue(PlanMath.autoName(listOf(start), null, 1, places = data.index).startsWith("Route,"))
    }

    @Test fun oneCoLocatedHutOpensDocWhileThePlaceNamesFilterKeepsTheGazetteerRecord() {
        val hut = nz.bushline.shared.doc.DocHut("doc:1", "1", "Te Wāhi 1", LatLon(-40.0004, 175.0), "Hut",
            mapOf("USER_STATUS" to listOf("CLOSED")))
        val doc = nz.bushline.app.doc.DocSnapshot(emptyList(), listOf(hut), emptyList(), file, file, null, "r", null, "")
        val search = MapSearch(doc, null)
        val data = catalog(1)
        val result = search.find("wahi", centre, SearchScope.All, data).single()
        assertTrue(result.closed)
        assertEquals(hut.id, search.find("", centre, SearchScope.All, data).single().id)
        assertEquals(hut.id, result.id)
        assertEquals(hut.position, result.at)
        assertNotNull(search.find("wahi", centre, SearchScope.Places, data).single().place)
    }

    @Test fun docNamesAreFoundInTheMapsWords() {
        fun hut(id: String, name: String) = nz.bushline.shared.doc.DocHut(id, id, name, centre, "Hut", emptyMap())
        val huts = listOf(hut("a", "Mt Arthur Hut"), hut("b", "Branch Bivvy"), hut("c", "St Jacob's Hut"))
        val doc = nz.bushline.app.doc.DocSnapshot(emptyList(), huts, emptyList(), file, file, null, "r", null, "")
        for ((query, id) in listOf("Mount Arthur" to "a", "Mt Arthur" to "a", "Branch Bivouac" to "b", "Saint Jacobs Hut" to "c", "st jacobs" to "c")) {
            assertEquals(query, listOf(id), MapSearch(doc, null).find(query, centre, SearchScope.All, catalog(1)).map { it.id })
        }
    }
}
