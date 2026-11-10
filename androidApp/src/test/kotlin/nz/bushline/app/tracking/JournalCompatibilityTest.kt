package nz.bushline.app.tracking

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * Walks already on phones were written by the follow-only recorder. These frames are its JSON as written,
 * by hand rather than by today's encoder, so a change to the record shape can't pass by rewriting both sides.
 */
class JournalCompatibilityTest {
    @get:Rule val temp = TemporaryFolder()

    private val time = """{"bootId":"boot-a","elapsedNanos":%d,"wallTimeMillis":%d}"""
    private fun at(s: Long) = time.format(s * 1_000_000_000, 1_790_000_000_000 + s * 1000)
    private val start = """{"sequence":0,"kind":"START","time":${at(100)},"sessionId":"old-walk",""" +
        """"section":{"routeId":"doc:T","revision":"r","partId":"part-1","vertices":[{"latitude":-41.0,"longitude":173.0,"elevation":null},""" +
        """{"latitude":-41.0,"longitude":173.004,"elevation":null}],"startMetres":0.0,"endMetres":330.0,"direction":"FORWARD"},""" +
        """"fixPolicy":{"maxAgeNanos":30000000000,"maxAccuracyMetres":50.0,"allowMock":false},""" +
        """"progressPolicy":{"maxTravelSpeedMetresPerSecond":4.0,"corridorMetres":30.0,"branchSeparationMetres":20.0,"maxContinuityNanos":120000000000},""" +
        """"fix":null,"progress":null,"projectionStatus":null,"gap":null,"schemaVersion":1}"""
    private fun fix(seq: Int, s: Long, lon: Double) = """{"sequence":$seq,"kind":"FIX","time":${at(s)},"sessionId":"old-walk","section":null,""" +
        """"fixPolicy":null,"progressPolicy":null,"fix":{"latitude":-41.0,"longitude":$lon,"time":${at(s)},"source":"gps","isMock":false,""" +
        """"horizontalAccuracyMetres":5.0,"altitude":null,"verticalAccuracyMetres":null,"speedMetresPerSecond":null,"bearingDegreesTrue":null,""" +
        """"speedAccuracyMetresPerSecond":null,"bearingAccuracyDegrees":null},"progress":{"originalDistanceMetres":84.0,"sectionTravelledMetres":84.0,""" +
        """"remainingMetres":246.0,"crossTrackMetres":0.0,"segmentIndex":0,"segmentFraction":0.25,"latitude":-41.0,"longitude":$lon,"profileElevation":null},""" +
        """"projectionStatus":"MATCHED","gap":null,"schemaVersion":1}"""
    private val stop = """{"sequence":3,"kind":"STOP","time":${at(103)},"sessionId":"old-walk","section":null,"fixPolicy":null,""" +
        """"progressPolicy":null,"fix":null,"progress":null,"projectionStatus":null,"gap":null,"schemaVersion":1}"""

    private fun write(file: File, frames: List<String>) = DataOutputStream(file.outputStream()).use { out ->
        for (f in frames) {
            val bytes = f.toByteArray()
            out.writeInt(bytes.size); out.write(bytes); out.writeInt(SessionJournal.crc(bytes))
        }
    }
    private val clock = object : TrackingClock {
        override fun now() = ClockReading("boot-a", 200_000_000_000, 1_790_000_200_000)
    }

    @Test fun aFinishedFollowedWalkStillReadsAsAWalkAndReopensWithItsSection() {
        val dir = temp.newFolder("recordings")
        write(File(dir, "old-walk.btrack"), listOf(start, fix(1, 101, 173.001), fix(2, 102, 173.002), stop))
        val library = LibraryStore(temp.newFolder(), dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        runBlocking { library.rescanWalks().join() }
        val walk = library.walks.value.single()
        assertEquals("Walk", walk.title)
        assertTrue(walk.finished)
        assertEquals(84.0, walk.distance, 1.0)
        RouteSessionRecorder.reopen(File(dir, "old-walk.btrack"), clock).use {
            assertEquals(SessionState.STOPPED, it.state)
            assertEquals("doc:T", it.section!!.definition.routeId)
        }
    }

    @Test fun anUnfinishedFollowFromBeforeTheUpdateRecoversAsAFollowStill() {
        val dir = temp.newFolder("recordings")
        write(File(dir, "old-walk.btrack"), listOf(start, fix(1, 101, 173.001)))
        File(dir, "current").writeText("old-walk.btrack\nTest Track")
        val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val store = SessionStore(dir, { clock }, CoroutineScope(SupervisorJob() + io), io)
        store.recover()
        val ui = runBlocking { withTimeout(10_000) { store.state.first { it?.recovered == true }!! } }
        assertTrue(ui.following)
        assertEquals(SessionState.PAUSED, ui.state)
        assertEquals(246.0, ui.lastAccepted!!.remainingMetres, 0.0)
        assertEquals("Recording paused · Test Track" to "Paused · last matched 240 m left", FollowText.notification(ui, clock.now()))
        runBlocking { store.stop() }
    }
}
