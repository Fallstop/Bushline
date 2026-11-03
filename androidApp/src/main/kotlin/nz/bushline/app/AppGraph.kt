package nz.bushline.app

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import nz.bushline.app.doc.DocRepository
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.imagery.ImageryRepository
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.tracking.SessionState
import nz.bushline.app.pack.FixtureInstaller
import nz.bushline.app.pack.MapPackState
import nz.bushline.app.pack.PackRepository
import nz.bushline.app.pack.PackServer
import nz.bushline.app.pack.SelectionPrefs
import nz.bushline.app.tracking.AndroidTrackingClock
import nz.bushline.app.tracking.CompassHub
import nz.bushline.app.tracking.LocationHub
import nz.bushline.app.tracking.SessionStore
import java.io.File
import java.util.concurrent.Executors

/**
 * Process-lifetime owners. Nothing here belongs to an Activity or composition: the download store,
 * the recording journal and the location source must survive rotation and outlive the UI.
 */
class AppGraph(context: Context) {
    private val app = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun serial(name: String) = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }
        .asCoroutineDispatcher()

    /** Location data and boot identities must not travel through backups. */
    private val privateRoot = app.noBackupFilesDir

    val tiles = nz.bushline.app.tileapi.TileRuntime(app, appScope)

    val packs = PackRepository(
        scope = appScope,
        storeDir = File(privateRoot, "pack-store"),
        server = PackServer(null),
        checkRelease = { tiles.refresh() },
        bundledInstaller = { FixtureInstaller(app).install() },
        assetExists = { path -> runCatching { app.assets.open(path).close() }.isSuccess },
        prefs = object : SelectionPrefs {
            private val p = app.getSharedPreferences("map", Context.MODE_PRIVATE)
            override fun load() = p.getString("source", null)
            override fun save(value: String) = p.edit { putString("source", value) }
        },
        io = serial("bushline-pack-store"),
    )

    /**
     * DOC reference data: the national snapshot from the current release, else the last one stored on
     * this device, else the bundled pack's demo data until W3 retires the pack.
     */
    private val docs = DocRepository(appScope, Dispatchers.IO, tiles.release, tiles.datasets,
        demo = packs.map.map { (it as? MapPackState.Ready)?.handle?.pack?.let(DocSnapshot::demo) })
    val doc: StateFlow<DocSnapshot?> = docs.snapshot

    /** Offline areas on the unified tile API: choosing, downloading in the background, updating. */
    val offline = nz.bushline.app.offline.OfflineAreas(app as android.app.Application, tiles, appScope, doc)

    /** Bundled aerial imagery: verified copy in filesDir/imagery, then an on-device AVIF decode probe. */
    val imagery = ImageryRepository(appScope, Dispatchers.IO, File(app.filesDir, "imagery"), app.assets::open)

    private val clock = { AndroidTrackingClock.from(app) }
    val location = LocationHub(app, clock)
    val compass = CompassHub(app, clock)
    val sessions = SessionStore(File(privateRoot, "recordings").apply { mkdirs() }, clock, appScope, serial("bushline-recording"))
    val library = LibraryStore(File(privateRoot, "library"), File(privateRoot, "recordings"), appScope, serial("bushline-library"),
        active = sessions::activeJournal)

    fun start() {
        tiles.start()
        docs.start()
        offline.start()
        packs.start()
        imagery.start()
        sessions.recover()
        library.start()
        appScope.launch {
            library.state.map { f -> f.layers.mapNotNull { l -> l.url?.let { runCatching { java.net.URI(it.replace(Regex("[{}]"), "")).host }.getOrNull() } }.toSet() }
                .distinctUntilChanged().collect { tiles.userHosts = it }
        }
        // A walk joins the library as soon as its recording stops.
        appScope.launch { sessions.state.map { it?.state }.distinctUntilChanged().collect { if (it == SessionState.STOPPED) library.rescanWalks() } }
    }
}
