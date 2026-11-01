package nz.bushline.app.pack

import nz.bushline.app.download.PackLease
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.pack.ManifestValidator
import java.io.File

/**
 * A pack the map may read, reference counted between the repository (its current selection) and
 * the map view that draws it. [onReleased] runs once both have let go, i.e. after the map's
 * MapLibre view was destroyed, which is when a download store lease may close.
 */
class MapPackHandle(val pack: InstalledPack, private val onReleased: () -> Unit = {}) {
    private var refs = 1

    @Synchronized fun retain(): Boolean {
        if (refs == 0) return false
        refs++
        return true
    }

    @Synchronized fun release() {
        if (refs == 0) return
        if (--refs == 0) onReleased()
    }

    @get:Synchronized val isReleased: Boolean get() = refs == 0
}

/** Turns a leased, verified hosted pack into the shape the map and panels already use. */
object HostedPackAdapter {
    /** DOC layers are parsed into memory; refuse anything far beyond a regional pack's size. */
    const val MAX_DOC_BYTES = 16L * 1024 * 1024

    fun adapt(lease: PackLease, readiness: Readiness): InstalledPack {
        check(readiness.renderable) { "Pack is stored but not displayable: ${readiness.problems}" }
        val stored = lease.pack
        // The projection is read-only here; the canonical hosted JSON stays untouched in the store.
        val manifest = stored.manifest.fixtureProjection()
        val problems = ManifestValidator.validate(manifest, FixtureInstaller.REQUIRED)
        check(problems.isEmpty()) { "Manifest problems: $problems" }
        val files = stored.files
        return InstalledPack(
            manifest = manifest,
            files = files,
            tracks = DocFeatures.parseTracks(bounded(files.getValue("doc-tracks"))),
            huts = DocFeatures.parseHuts(bounded(files.getValue("doc-huts"))),
            origin = PackOrigin.Downloaded(stored.manifest.revision),
            coverage = PackCoverage.parse(stored.manifest.sourceManifestJson),
            sourceJson = stored.manifest.sourceManifestJson,
        )
    }

    private fun bounded(f: File): String {
        check(f.length() <= MAX_DOC_BYTES) { "DOC layer ${f.length()} bytes exceeds the in-memory limit" }
        return f.readText()
    }
}
