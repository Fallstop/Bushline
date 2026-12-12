package nz.bushline.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import nz.bushline.app.tracking.AndroidTrackingClock
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.RecordingNotification
import nz.bushline.app.tracking.RouteSessionRecorder
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.app.tracking.SessionStore
import nz.bushline.app.tracking.TrackingService
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.TrackVertex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Starts following a real DOC part from route details, then pauses, resumes and ends through the
 * follow strip, checking the foreground service notification, location demand and journal agree.
 */
@RunWith(AndroidJUnit4::class)
class TrackingServiceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as BushlineApplication
    private val graph get() = app.graph

    @Before fun grant() {
        // Granting does not restart the app process, unlike revoking; denial paths are host-tested.
        val perms = listOfNotNull(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null)
        perms.forEach { instrumentation.uiAutomation.grantRuntimePermission(app.packageName, it) }
        rule.runOnUiThread { graph.location.refreshAccess() }
    }

    private fun notification(): Notification? = app.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.id == RecordingNotification.ID }?.notification

    private fun title() = notification()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun waitFor(ms: Long = 20_000, what: String, p: () -> Boolean) = try { rule.waitUntil(ms) { p() } }
        catch (e: Throwable) { throw AssertionError("Timed out: $what. Session ${graph.sessions.state.value}, notification ${title()}", e) }

    @Test fun journalFailureStopsTheServiceNotificationAndRecordingDemand() {
        val section = SectionDefinition("test:failure", "r1", "part-1",
            listOf(TrackVertex(-41.0, 173.0), TrackVertex(-41.0, 173.02)), 0.0, 1000.0)
        graph.sessions.prepare(section, "Write failure test")
        rule.runOnUiThread { TrackingService.startForeground(rule.activity, TrackingService.ACTION_START) }
        waitFor(what = "recording attached") {
            graph.sessions.state.value?.state == SessionState.ACTIVE &&
                LocationDemand.RECORDING in graph.location.live.value.demands && notification() != null
        }
        try {
            // A closed backing file makes the next real journal write fail.
            val recorder = SessionStore::class.java.getDeclaredField("recorder").apply { isAccessible = true }.get(graph.sessions)!!
            val journal = RouteSessionRecorder::class.java.getDeclaredField("journal").apply { isAccessible = true }.get(recorder)!!
            // A class literal lets R8 resolve the field when it rewrites the test APK.
            val file = SessionJournal::class.java.getDeclaredField("io").apply { isAccessible = true }.get(journal) as java.io.RandomAccessFile
            file.close()
            runBlocking { graph.sessions.markGap(GapReason.LOST_FIX).join() }
            waitFor(what = "failed recording stopped") {
                graph.sessions.state.value?.state == SessionState.STOPPED && graph.sessions.state.value?.problem != null
            }
            waitFor(what = "failed recording released") {
                notification() == null && LocationDemand.RECORDING !in graph.location.live.value.demands
            }
        } finally {
            rule.runOnUiThread { app.stopService(TrackingService.intent(app, TrackingService.ACTION_STOP)) }
            runBlocking { graph.sessions.stop(); graph.sessions.dismiss().join() }
        }
    }

    private fun text() = notification()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @Test fun aMatchGoesStaleInNotificationAndStripWithNoFurtherFixes() =
        assertStaleAfterSilence(offRoute = false)

    @Test fun anOffRouteFixGoesStaleInNotificationAndStripWithNoFurtherFixes() =
        assertStaleAfterSilence(offRoute = true)

    private fun assertStaleAfterSilence(offRoute: Boolean) {
        val section = SectionDefinition("test:stale", "r1", "part-1",
            listOf(TrackVertex(-41.0, 173.0), TrackVertex(-41.0, 173.02)), 0.0, 1000.0)
        graph.sessions.prepare(section, "Stale test")
        rule.runOnUiThread { TrackingService.startForeground(rule.activity, TrackingService.ACTION_START) }
        waitFor(what = "recording attached") {
            graph.sessions.state.value?.state == SessionState.ACTIVE && notification() != null &&
                LocationDemand.RECORDING in graph.location.live.value.demands
        }
        try {
            // Starting the service directly bypasses the normal Follow action. Show its strip
            // even when there was a plan to restore, keeping the interrupted draft available.
            val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[nz.bushline.app.shell.ShellViewModel::class.java]
            rule.runOnUiThread {
                vm.update { it.recordingHome() }
                // Keep emulator GPS out so time is the only thing that changes after this fix.
                graph.location.setRecordingSink(null)
            }
            val recorder = SessionStore::class.java.getDeclaredField("recorder").apply { isAccessible = true }.get(graph.sessions)
                as RouteSessionRecorder
            val now = AndroidTrackingClock.from(app).now()
            val agedFix = PositionFix(-41.0, 173.005, now.copy(elapsedNanos = now.elapsedNanos - 25_000_000_000L), "gps", false, 5.0)
            runBlocking { graph.sessions.accept(agedFix, recorder.callbackToken()).join() }
            if (offRoute) runBlocking {
                graph.sessions.accept(agedFix.copy(latitude = -41.01,
                    time = now.copy(elapsedNanos = now.elapsedNanos - 24_000_000_000L)), recorder.callbackToken()).join()
            }
            val currentLabel = if (offRoute) "Off route" else "On the track"
            waitFor(what = "fresh classification") { text()?.startsWith("$currentLabel · ") == true }
            // The notification can be posted before the activity has collected and drawn the fix.
            rule.waitUntil(4_000) { rule.onAllNodesWithText(currentLabel).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(currentLabel).assertExists()
            waitFor(15_000, "stale by time alone") { text()?.startsWith("No recent position · last matched ") == true }
            rule.waitUntil(5_000) { rule.onAllNodesWithText("No recent position").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("last matched ·", substring = true).assertExists()
            val ui = graph.sessions.state.value!!
            assertEquals("no new fix arrived", if (offRoute) 2 else 1, ui.fixCount)
            assertNull("the 35 s loss gap had not fired yet: the refresh came from the fix's age", ui.lastGap)
        } finally {
            rule.runOnUiThread { TrackingService.send(app, TrackingService.ACTION_STOP) }
            waitFor(what = "stopped") { notification() == null && graph.sessions.state.value?.state == SessionState.STOPPED }
            runBlocking { graph.sessions.dismiss().join() }
        }
    }

    @Test fun recordAWalkFromHomeRunsWithNoRouteAndEndsAsAWalkInTheLibrary() {
        waitFor(30_000, "map") { rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Scale ruler", substring = true), true).fetchSemanticsNodes().isNotEmpty() }
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[nz.bushline.app.shell.ShellViewModel::class.java]
        rule.runOnUiThread { vm.update { it.home() } }
        rule.onNodeWithTag("record").performClick()

        waitFor(what = "active session") { graph.sessions.state.value?.state == SessionState.ACTIVE }
        assertNull("no route to follow", graph.sessions.state.value!!.section)
        assertTrue("a free recording follows movement", vm.state.value.keepCentred)
        waitFor(what = "foreground notification") { title()?.startsWith("Walk") == true }
        assertTrue(LocationDemand.RECORDING in graph.location.live.value.demands)
        rule.onNodeWithTag("walk-summary").assertExists()

        rule.onNodeWithContentDescription("Pause recording").performClick()
        waitFor(what = "paused notification") { title()?.startsWith("Recording paused · Walk") == true }
        if (!vm.state.value.locate) waitFor(what = "paused camera released") { !vm.state.value.keepCentred }
        rule.onNodeWithContentDescription("Resume recording").performClick()
        waitFor(what = "resumed") { graph.sessions.state.value?.state == SessionState.ACTIVE && LocationDemand.RECORDING in graph.location.live.value.demands }
        assertTrue("resuming in the app follows movement", vm.state.value.keepCentred)

        rule.runOnUiThread { vm.update { it.copy(detent = nz.bushline.app.shell.Detent.Full) } }
        rule.onNode(hasText("End walk") and hasClickAction()).performScrollTo().performClick()
        rule.onAllNodes(hasText("End walk") and hasClickAction()).onLast().performScrollTo().performClick()
        waitFor(what = "stopped") { graph.sessions.state.value?.state == SessionState.STOPPED }
        waitFor(what = "notification removed") { notification() == null }
        val id = graph.sessions.state.value!!.sessionId
        rule.onNode(hasText("Done") and hasClickAction()).performClick()
        waitFor(what = "listed as a walk") { graph.library.walks.value.any { it.id == id && it.finished } }

        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(File(File(app.noBackupFilesDir, "recordings"), "$id.btrack"), AndroidTrackingClock.from(app), onRecord = records::add).close()
        assertNull(records.first().section)
        assertEquals(listOf(RecordKind.START, RecordKind.PAUSE, RecordKind.RESUME, RecordKind.STOP),
            records.map { it.kind }.filter { it != RecordKind.FIX && it != RecordKind.GAP })
    }

    @Test fun aDoubleStartKeepsLocationAttachedToTheWalkThatStarted() {
        // A double tap prepares twice and sends two starts; only one finds the prepared walk.
        rule.runOnUiThread {
            graph.sessions.prepareWalk("Walk, double tap")
            TrackingService.startForeground(app, TrackingService.ACTION_START)
            graph.sessions.prepareWalk("Walk, double tap")
            TrackingService.startForeground(app, TrackingService.ACTION_START)
        }
        try {
            waitFor(what = "active session") { graph.sessions.state.value?.state == SessionState.ACTIVE }
            waitFor(what = "notification") { title() == "Walk, double tap" }
            Thread.sleep(1_500)
            assertTrue("location still feeds the walk", LocationDemand.RECORDING in graph.location.live.value.demands)
            assertEquals(SessionState.ACTIVE, graph.sessions.state.value?.state)
        } finally {
            rule.runOnUiThread { TrackingService.send(app, TrackingService.ACTION_STOP) }
            waitFor(what = "stopped") { notification() == null && graph.sessions.state.value?.state == SessionState.STOPPED }
            runBlocking { graph.sessions.dismiss().join() }
        }
    }

    @Test fun followRunsAsForegroundServiceAndPauseResumeEndAgreeWithTheNotification() {
        waitFor(30_000, "map") { rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Scale ruler", substring = true), true).fetchSemanticsNodes().isNotEmpty() }
        val track = graph.doc.value!!.tracks.first { it.parts.size == 1 }
        // Track names repeat across DOC assets, so select by identity; the rest goes through the UI.
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[nz.bushline.app.shell.ShellViewModel::class.java]
        rule.runOnUiThread { vm.update { it.selectTrack(track.id) } }
        rule.onNode(hasText("Follow") and hasClickAction()).performClick()
        rule.onNode(hasText("Start walk") and hasClickAction()).performClick()

        waitFor(what = "active session") { graph.sessions.state.value?.state == SessionState.ACTIVE }
        waitFor(what = "foreground notification") { title()?.startsWith("Following ${track.name}") == true }
        assertTrue("follow centres on the walker", vm.state.value.keepCentred)
        rule.runOnUiThread { vm.releaseCamera() }
        assertFalse("browsing releases the camera", vm.state.value.keepCentred)
        assertEquals("browsing keeps recording", SessionState.ACTIVE, graph.sessions.state.value?.state)
        assertTrue(LocationDemand.RECORDING in graph.location.live.value.demands)
        assertEquals(listOf("Pause", "End"), notification()!!.actions.map { it.title.toString() })

        rule.onNodeWithContentDescription("Pause recording").performClick()
        waitFor(what = "paused") { graph.sessions.state.value?.state == SessionState.PAUSED }
        waitFor(what = "paused notification") { title()?.startsWith("Recording paused") == true }
        assertEquals("Resume", notification()!!.actions.first().title.toString())
        assertTrue("location released while paused", LocationDemand.RECORDING !in graph.location.live.value.demands)

        rule.onNodeWithContentDescription("Resume recording").performClick()
        waitFor(what = "resumed") { graph.sessions.state.value?.state == SessionState.ACTIVE && LocationDemand.RECORDING in graph.location.live.value.demands }
        assertTrue("resuming in the app follows movement", vm.state.value.keepCentred)

        rule.runOnUiThread { vm.update { it.copy(detent = nz.bushline.app.shell.Detent.Full) } }
        rule.onNode(hasText("End walk") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithText("End this walk?", substring = true).performScrollTo()
        rule.onAllNodes(hasText("End walk") and hasClickAction()).onLast().performScrollTo().performClick()
        waitFor(what = "stopped") { graph.sessions.state.value?.state == SessionState.STOPPED }
        waitFor(what = "notification removed") { notification() == null }
        assertTrue(LocationDemand.RECORDING !in graph.location.live.value.demands)
        rule.onNode(hasText("Done") and hasClickAction()).performClick()
        waitFor(what = "strip dismissed") { graph.sessions.state.value == null }

        val dir = File(app.noBackupFilesDir, "recordings")
        val journal = dir.listFiles()!!.filter { it.name.endsWith(".btrack") }.maxBy { it.lastModified() }
        val records = mutableListOf<SessionRecord>()
        RouteSessionRecorder.reopen(journal, nz.bushline.app.tracking.AndroidTrackingClock.from(app), onRecord = records::add).close()
        val kinds = records.map { it.kind }.filter { it != RecordKind.FIX && it != RecordKind.GAP }
        assertEquals(listOf(RecordKind.START, RecordKind.PAUSE, RecordKind.RESUME, RecordKind.STOP), kinds)
        assertEquals(GapReason.PAUSED, records.first { it.kind == RecordKind.PAUSE }.gap)
        assertEquals(track.id, records.first().section!!.routeId)
        assertEquals("part-1", records.first().section!!.partId)
        assertNull(File(dir, "current").takeIf { it.exists() })
    }
}
