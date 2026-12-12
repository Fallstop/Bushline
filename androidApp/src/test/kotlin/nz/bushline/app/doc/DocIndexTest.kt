package nz.bushline.app.doc

import nz.bushline.app.tileapi.DatasetStore.Index
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DocIndexTest {
    @get:Rule val directory = TemporaryFolder()

    private val point = LatLon(-0.0, -179.123456789012, -3.00105)
    private val fields = mapOf("a" to listOf("", "one", null, "one"), "" to emptyList())
    private val hut = DocHut("h", "H1", "Tūtoko", point, null, fields)
    private val track = DocTrack(
        "t", "T1", "Pūkeko",
        listOf(List(3157) { i -> LatLon(-41.0 + 1e-6 * i, 172.53 + kotlin.math.sin(i.toDouble()), i.toDouble()) },
            listOf(point, LatLon(-40.1, 176.1))),
        fields, "default geometry", true,
    )
    private val features = DocIndex.Features(listOf(track), listOf(hut), emptyList())

    @Test fun exactTriplesNegativeZeroMultipartRepeatedStringsAndNulls() {
        val file = File(directory.root, "doc.index")
        assertSame(features, DocIndex.features(Index(file), "r1") { features })
        val loaded = DocIndex.features(Index(file), "r1") { error("reparsed") }
        assertEquals(features, loaded)
        assertEquals(listOf("a", ""), loaded.tracks.single().characteristics.keys.toList())
        assertEquals(listOf("", "one", null, "one"), loaded.huts.single().characteristics["a"])
        val changed = features.copy(tracks = emptyList())
        assertSame(changed, DocIndex.features(Index(file), "r2") { changed })
        assertEquals(changed, DocIndex.features(Index(file), "r2") { error("reparsed") })
    }

    @Test fun missingAndBadIndexesOnlyCostAParse() {
        val file = File(directory.root, "doc.index")
        DocIndex.features(Index(file), "a") { features }
        val ok = file.readBytes()
        for (damage in listOf(ok.copyOf(9), ok.clone().apply { this[lastIndex - 7] = (this[lastIndex - 7] + 1).toByte() })) {
            file.writeBytes(damage)
            assertSame(features, DocIndex.features(Index(file), "a") { features })
            assertEquals(features, DocIndex.features(Index(file), "a") { error("repair failed") })
        }
        val missingParent = File(directory.root, "gone/doc.index")
        assertSame(features, DocIndex.features(Index(missingParent), "a") { features })
        assertThrows(IllegalStateException::class.java) { DocIndex.features(Index(file), "b") { error("invalid source data") } }
        assertEquals(features, DocIndex.features(Index(file), "a") { error("previous index should survive") })
    }

    @Test fun firstLaunchCanUseTheDataBeforeTheIndexIsWritten() {
        val file = File(directory.root, "doc.index")
        val queue = ArrayList<Runnable>()
        val target = Index(file) { queue.add(it) }
        assertSame(features, DocIndex.features(target, "a") { features })
        assertFalse(file.exists())
        File(directory.root, "doc.index~tmp").writeText("interrupted")
        queue.single().run()
        assertEquals(features, DocIndex.features(target, "a") { error("reparsed") })
        assertEquals(listOf("doc.index"), directory.root.listFiles()?.map { it.name })
    }

    @Test fun guideIncludesAbsentGroupsPositionsOptionalFieldsAndExactSourceOffsets() {
        val file = File(directory.root, "doc-guide.index")
        val refs = mapOf(
            "huts" to listOf(GuideRef("h1", null, "Kea", null, null, null, 10, 400, bunks = 8)),
            "walks" to listOf(GuideRef("w", "walk", "Tūtoko", point, "Hard", "2 hours", 68444, 103423,
                bounds = BoundingBox(170.1, -41.1, 171.1, -40.1))),
        )
        DocIndex.guide(Index(file), "a") { refs }
        assertEquals(refs, DocIndex.guide(Index(file), "a") { error("reparsed") })
        assertSame(features, DocIndex.features(Index(file), "a") { features })
        assertSame(refs, DocIndex.guide(Index(file), "a") { refs })
    }
}
