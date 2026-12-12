package nz.bushline.app.library

import nz.bushline.app.download.DurableFiles
import nz.bushline.app.shell.DraftStore
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.plan.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.system.measureNanoTime

class RouteFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = tmp.root
    private val file get() = File(root, "library.json")
    private val store get() = RouteFiles(root)
    private fun generated(n: Int, offset: Int = 0): SavedRoute {
        val line = List(n) { i ->
            Pt(-(410000000 + i + offset) / 1e7, (1730000000L + i * 7 % 16384) / 1e7,
                (i % 5499) / 10.0, 1_790_000_000_000L + i * 1000)
        }
        return ImportDraft.route("id$offset", "Tūī ${offset + 1}", listOf(line.take(n / 2), line.drop(n / 2)),
            ImportedFrom("tūī.gpx", "test", 120), 123).copy(follow = true, pointNames = mapOf(0 to "Hut"))
    }

    @Test fun legacyReadDoesNotChangeDiskAndAnInterruptedFirstWriteCanBeRetried() {
        val old = LibraryFile(routes = listOf(generated(540)))
        val json = LibraryCodec.encode(old)
        file.writeText(json)
        assertEquals(old, store.read())
        assertEquals(json, file.readText())
        val interrupted = RouteFiles(root, object : DurableFiles() {
            override fun move(source: File, target: File) {
                if (target == file) throw IOException("out of space")
                super.move(source, target)
            }
        })
        assertThrows(IOException::class.java) { interrupted.write(old) }
        assertEquals(json, file.readText())
        val again = store.read()
        assertEquals(old, again)
        val next = store.write(again)
        assertEquals(2, next.schemaVersion)
        assertEquals(old.routes.single(), store.open(store.read().routes.single()))
    }

    @Test fun importedSegmentKeysSurviveArchiveAndColdIndexRead() {
        val source = generated(1800)
        store.write(LibraryFile(routes = listOf(source)))
        val archive = requireNotNull(store.read().routes.single().archive)
        assertEquals(2, archive.importedKeys.distinct().size)
    }

    @Test fun duplicateContentHasOneFileAndOnlyTheLastDeleteFreesIt() {
        val a = generated(1200)
        val b = a.copy(name = "Second", id = "another")
        val small = generated(10, 1)
        val rows = store.write(LibraryFile(routes = listOf(a, b, small)))
        val dir = File(root, "shapes")
        assertEquals(1, dir.list()!!.size)
        assertNull(rows.routes.last().archive)
        val single = store.write(rows.copy(routes = rows.routes.drop(1)))
        assertEquals(b, store.open(single.routes.first()))
        assertEquals(small, store.open(single.routes.last()))
        val after = store.write(single.copy(routes = listOf(small)))
        assertEquals(1, after.schemaVersion)
        assertEquals(0, dir.list()!!.size)
        assertEquals(after, store.read())
    }

    @Test fun aCorruptFileCannotBecomeAnEmptyExportOrOverwriteAnotherRoute() {
        val a = generated(1500)
        val b = generated(1500, 1)
        val rows = store.write(LibraryFile(routes = listOf(a, b)))
        val bad = rows.routes.first()
        val shape = File(root, "shapes/${bad.archive!!.sha256}.gz")
        val bytes = shape.readBytes()
        bytes[55] = (bytes[55].toInt() xor 1).toByte()
        shape.writeBytes(bytes)
        assertThrows(IOException::class.java) { store.open(bad) }
        assertThrows(IllegalArgumentException::class.java) { Exchange.routeGpx(bad) }
        assertThrows(IllegalArgumentException::class.java) { PlanMath.editDraft(bad) }
        assertEquals(b, store.open(store.read().routes.last()))
        assertTrue(shape.exists())
    }

    @Test fun largeTimedTrackIsLazyOnRestartAndAnUnrelatedSaveNeverRewritesIt() {
        val route = generated(90_000)
        val library = LibraryFile(routes = listOf(route))
        val original = LibraryCodec.encode(library).encodeToByteArray().size
        val saved = measureNanoTime { store.write(library) }
        lateinit var read: LibraryFile
        val opened = measureNanoTime { read = store.read() }
        val stub = read.routes.single()
        val ref = requireNotNull(stub.archive)
        assertTrue(stub.legs.isEmpty())
        assertEquals(2, ref.outline.size)
        assertEquals(route.length, stub.length, 0.0)
        assertEquals(route.bounds, stub.bounds)
        assertEquals(route.followedShare, stub.followedShare, 0.0)
        assertTrue(ref.bytes < original / 2)
        assertTrue(file.length() < 12_000)
        val originalFile = File(root, "shapes/${ref.sha256}.gz")
        originalFile.setLastModified(1_500_000L)
        val updated = read.copy(places = listOf(SavedPlace("P", "Hut", Pt(-41.0, 173.0), createdMillis = 0)))
        val edit = measureNanoTime { store.write(updated) }
        assertEquals(1_500_000L, originalFile.lastModified())
        lateinit var full: SavedRoute
        val expanded = measureNanoTime { full = store.open(stub) }
        assertEquals(route, full)
        val draft = DraftStore(File(root, "draft"))
        draft.save(PlanMath.editDraft(full))
        val continued = draft.load(read.routes, store::open)!!
        val savedAgain = PlanMath.save(continued, PlanLegs().legs(continued), null, existing = stub)
        assertEquals(route.legs, savedAgain.legs)
        assertEquals(Exchange.routeGpx(route), Exchange.routeGpx(savedAgain))
        println("route storage bytes json=$original compressed=${ref.bytes} index=${file.length()} " +
            "ms save=${saved / 1e6} read=${opened / 1e6} edit=${edit / 1e6} expand=${expanded / 1e6}")
    }
}
