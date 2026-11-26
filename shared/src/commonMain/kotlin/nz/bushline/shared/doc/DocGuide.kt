package nz.bushline.shared.doc

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon

/** One piece of DOC's text, in DOC's words: a small heading, a paragraph or a list item. */
data class GuideBlock(val kind: Kind, val text: String) {
    enum class Kind { Heading, Paragraph, Item }
}

/** One of a DOC page's accordion sections. [volatile] ones are about fees, bookings or prices. */
data class GuideSection(val title: String, val blocks: List<GuideBlock>, val volatile: Boolean)

/** A key detail as DOC lists it: "Bookings" → ["Bookings required"]. */
data class GuideDetail(val label: String, val lines: List<String>)

/** A photo's file on Bushline's server: [url] is `/v1/o/<sha256>.avif`. */
data class GuideImage(val w: Int, val h: Int, val bytes: Long, val url: String) {
    /** The SHA-256 the server names the file by, so what is fetched can be checked. */
    val sha256: String? get() = SHA.matchEntire(url)?.groupValues?.get(1)

    private companion object { val SHA = Regex("/v1/o/([0-9a-f]{64})\\.avif") }
}

/** A gallery photo DOC licenses for reuse, with everything its credit needs. */
data class GuidePhoto(
    val title: String?, val alt: String?, val credit: String?, val creditUrl: String?, val licensor: String?,
    val licence: String?, val licenceUrl: String?, val attribution: String?, val source: String?,
    val thumb: GuideImage?, val full: GuideImage?,
)

/** A current DOC alert for a hut, campsite or walk. [date] is as DOC prints it ("2 November 2026"). */
data class GuideAlert(val date: String?, val heading: String, val blocks: List<GuideBlock>)

/** One place's alerts and when DOC's list was fetched (UTC ISO); guides before 2026-11-26 have no [fetchedAt]. */
data class GuideAlerts(val fetchedAt: String?, val alerts: List<GuideAlert>)

/** What DOC says about one hut, campsite or walk. Fields DOC left empty are null or empty. */
data class GuideEntry(
    val id: String,
    /** "hut", "campsite" or "walk". */
    val kind: String?,
    val name: String,
    val intro: String?,
    val url: String?,
    val category: String?,
    val bookable: Boolean?,
    /** Walking time from the nearest road end, as DOC words it ("1-3 hours"). */
    val roadEnd: String?,
    val facilities: List<String>,
    val dogs: String?,
    val difficulty: String?,
    val time: String?,
    val details: List<GuideDetail>,
    val sections: List<GuideSection>,
    /** Text from a page with no sections, shown in place of them. */
    val body: List<GuideBlock>,
    val photos: List<GuidePhoto>,
    /** Walks only, from DOC's tracks API (2026-11-26 guide on): its words, e.g. "800 m". */
    val distance: String? = null,
    /** True only when DOC marks the walk suitable for wheelchairs and buggies. */
    val wheelchairs: Boolean = false,
    val mtbTime: String? = null,
    val mtbDifficulty: String? = null,
) {
    fun detail(label: String): List<String> = details.firstOrNull { it.label.equals(label, true) }?.lines.orEmpty()
}

/**
 * Where one feature sits in its file, and what lists and searches need without reading the rest. Its
 * full entry is [DocGuideFiles.entry] on bytes [start] until [end].
 */
data class GuideRef(
    val id: String, val kind: String?, val name: String,
    /** Where the walk starts or DOC pins it: `marker`, else the Point, else the line's first vertex. */
    val at: LatLon?,
    val difficulty: String?, val time: String?, val start: Int, val end: Int,
    /** A hut's bunks as DOC's guide gives them; newer than the national snapshot's count. */
    val bunks: Int? = null,
    /** The box around a walk's line, when the guide has its line; read it with [DocGuideFiles.line]. */
    val bounds: BoundingBox? = null,
)

/**
 * Reads the `doc-guide` dataset's GeoJSON (docs/doc-guide.md "Schema"). The walks file alone is five
 * megabytes of text, so a launch only indexes the files; a page reads its one feature when it opens.
 */
object DocGuideFiles {
    /** Every feature with an id, in file order. */
    fun index(bytes: ByteArray): List<GuideRef> {
        val r = JsonBytes(bytes)
        val out = ArrayList<GuideRef>()
        r.obj { key ->
            if (key != "features") return@obj r.skip()
            out.clear()
            r.array {
                r.peek()
                val start = r.i
                val ref = summary(r)
                ref?.let { out += it.copy(start = start, end = r.i) }
            }
        }
        if (r.peek() != -1) r.fail("text after the collection")
        return out
    }

    /** One feature, from the bytes an index entry points at. */
    fun entry(feature: ByteArray): GuideEntry {
        val r = JsonBytes(feature)
        var id: String? = null
        var e: GuideEntry? = null
        r.obj { key ->
            when (key) {
                "id" -> id = r.textOrSkip()
                "properties" -> e = properties(r)
                else -> r.skip()
            }
        }
        val props = requireNotNull(e) { "Guide feature has no properties" }
        return props.copy(id = requireNotNull(id) { "Guide feature has no id" })
    }

    fun entry(file: ByteArray, ref: GuideRef): GuideEntry = entry(file.copyOfRange(ref.start, ref.end))

    /** One feature's line, each piece its own list; empty for a Point or no geometry. */
    fun line(feature: ByteArray): List<List<LatLon>> {
        val r = JsonBytes(feature)
        val lines = ArrayList<MutableList<LatLon>>()
        r.obj { key -> if (key == "geometry") r.geometry(lines) else r.skip() }
        return lines.filter { it.size >= 2 }
    }

    /** Current alerts by hut, campsite or walk id. */
    fun alerts(bytes: ByteArray): Map<String, GuideAlerts> {
        val r = JsonBytes(bytes)
        val out = LinkedHashMap<String, GuideAlerts>()
        r.obj { key ->
            if (key != "features") return@obj r.skip()
            r.array {
                var id: String? = null
                var fetchedAt: String? = null
                var alerts: List<GuideAlert> = emptyList()
                r.obj { k ->
                    when (k) {
                        "id" -> id = r.textOrSkip()
                        "properties" -> r.obj { p ->
                            when (p) {
                                "alerts" -> alerts = list(r) { alert(r) }.filterNotNull()
                                "fetchedAt" -> fetchedAt = r.textOrSkip()
                                else -> r.skip()
                            }
                        }
                        else -> r.skip()
                    }
                }
                id?.takeIf { alerts.isNotEmpty() }?.let { out[it] = GuideAlerts(fetchedAt, alerts) }
            }
        }
        return out
    }

    private fun summary(r: JsonBytes): GuideRef? {
        var id: String? = null
        var geometry: GeometrySummary? = null
        var marker: LatLon? = null
        var kind: String? = null; var name: String? = null; var difficulty: String? = null; var time: String? = null
        var bunks: Int? = null
        r.obj { key ->
            when (key) {
                "id" -> id = r.textOrSkip()
                "geometry" -> geometry = r.geometry()
                "properties" -> r.obj { k ->
                    when (k) {
                        "kind" -> kind = r.textOrSkip()
                        "name" -> name = r.textOrSkip()
                        "difficulty" -> difficulty = r.textOrSkip()
                        "time" -> time = r.textOrSkip()
                        "bunks" -> bunks = r.textOrSkip()?.toIntOrNull()?.takeIf { it > 0 }
                        "marker" -> marker = if (r.peek() == '['.code && r.startsWithNumber()) r.position() else { r.skip(); null }
                        else -> r.skip()
                    }
                }
                else -> r.skip()
            }
        }
        val at = marker ?: geometry?.first
        return id?.let { GuideRef(it, kind, name ?: "Unnamed", at, difficulty, time, 0, 0, bunks, geometry?.bounds) }
    }

    private fun properties(r: JsonBytes): GuideEntry {
        var kind: String? = null; var name: String? = null; var intro: String? = null; var url: String? = null
        var category: String? = null; var bookable: Boolean? = null; var roadEnd: String? = null; var dogs: String? = null
        var difficulty: String? = null; var time: String? = null
        var facilities = emptyList<String>(); var details = emptyList<GuideDetail>(); var sections = emptyList<GuideSection>()
        var body = emptyList<GuideBlock>(); var photos = emptyList<GuidePhoto>()
        var distance: String? = null; var wheelchairs = false; var mtb: Map<String, String?> = emptyMap()
        r.obj { k ->
            when (k) {
                "kind" -> kind = r.textOrSkip()
                "name" -> name = r.textOrSkip()
                "intro" -> intro = r.textOrSkip()
                "url" -> url = r.textOrSkip()
                "category" -> category = r.textOrSkip()
                "bookable" -> bookable = r.textOrSkip()?.toBooleanStrictOrNull()
                "roadEnd" -> roadEnd = r.textOrSkip()
                "dogs" -> dogs = r.textOrSkip()
                "difficulty" -> difficulty = r.textOrSkip()
                "time" -> time = r.textOrSkip()
                "facilities" -> facilities = strings(r)
                "details" -> details = list(r) { detail(r) }.filterNotNull()
                "sections" -> sections = list(r) { section(r) }.filterNotNull()
                "body" -> body = blocks(r)
                "photos" -> photos = list(r) { photo(r) }.filterNotNull()
                "distance" -> distance = r.textOrSkip()
                "wheelchairs" -> wheelchairs = r.textOrSkip() == "true"
                "mtb" -> mtb = if (r.peek() == '{'.code) HashMap<String, String?>().also { m -> r.obj { key -> m[key] = r.textOrSkip() } } else { r.skip(); emptyMap() }
                else -> r.skip()
            }
        }
        return GuideEntry("", kind, name ?: "Unnamed", intro?.ifBlank { null }, url, category, bookable, roadEnd, facilities, dogs,
            difficulty, time, details, sections, body, photos, distance?.ifBlank { null }, wheelchairs, mtb["time"], mtb["difficulty"])
    }

    private fun detail(r: JsonBytes): GuideDetail? {
        var label: String? = null; var lines = emptyList<String>()
        r.obj { k -> when (k) { "label" -> label = r.textOrSkip(); "lines" -> lines = strings(r); else -> r.skip() } }
        return label?.let { GuideDetail(it, lines) }
    }

    private fun section(r: JsonBytes): GuideSection? {
        var title: String? = null; var blocks = emptyList<GuideBlock>(); var volatile = false
        r.obj { k ->
            when (k) {
                "title" -> title = r.textOrSkip()
                "blocks" -> blocks = blocks(r)
                "volatile" -> volatile = r.textOrSkip() == "true"
                else -> r.skip()
            }
        }
        return title?.takeIf { blocks.isNotEmpty() }?.let { GuideSection(it, blocks, volatile) }
    }

    private fun alert(r: JsonBytes): GuideAlert? {
        var date: String? = null; var heading: String? = null; var blocks = emptyList<GuideBlock>()
        r.obj { k ->
            when (k) {
                "date" -> date = r.textOrSkip()
                "heading" -> heading = r.textOrSkip()
                "blocks" -> blocks = blocks(r)
                else -> r.skip()
            }
        }
        return heading?.let { GuideAlert(date, it, blocks) }
    }

    /** `[kind, text]` pairs; a kind this reader does not know reads as a paragraph rather than losing DOC's text. */
    private fun blocks(r: JsonBytes): List<GuideBlock> = list(r) {
        if (r.peek() != '['.code) { r.skip(); return@list null }
        val parts = strings(r)
        val text = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return@list null
        val kind = when (parts[0]) { "h" -> GuideBlock.Kind.Heading; "li" -> GuideBlock.Kind.Item; else -> GuideBlock.Kind.Paragraph }
        GuideBlock(kind, text)
    }.filterNotNull()

    private fun photo(r: JsonBytes): GuidePhoto? {
        val f = HashMap<String, String?>()
        var thumb: GuideImage? = null; var full: GuideImage? = null
        r.obj { k ->
            if (k != "variants") f[k] = r.textOrSkip()
            else r.array {
                var name: String? = null; var w = 0; var h = 0; var bytes = 0L; var url: String? = null
                r.obj { v ->
                    when (v) {
                        "name" -> name = r.textOrSkip()
                        "w" -> w = r.textOrSkip()?.toIntOrNull() ?: 0
                        "h" -> h = r.textOrSkip()?.toIntOrNull() ?: 0
                        "bytes" -> bytes = r.textOrSkip()?.toLongOrNull() ?: 0
                        "url" -> url = r.textOrSkip()
                        else -> r.skip()
                    }
                }
                val image = url?.takeIf { w > 0 && h > 0 }?.let { GuideImage(w, h, bytes, it) }
                when (name) { "thumb" -> thumb = image; "full" -> full = image }
            }
        }
        if (thumb == null && full == null) return null
        return GuidePhoto(f["title"], f["alt"], f["credit"], f["creditUrl"], f["licensor"], f["licence"], f["licenceUrl"], f["attribution"], f["source"],
            thumb ?: full, full ?: thumb)
    }

    private fun strings(r: JsonBytes): List<String> = list(r) { r.textOrSkip() }.filterNotNull()

    /** An array's elements, or nothing when the value here is not an array. */
    private inline fun <T> list(r: JsonBytes, crossinline element: () -> T): List<T> {
        if (r.peek() != '['.code) { r.skip(); return emptyList() }
        val out = ArrayList<T>()
        r.array { out += element() }
        return out
    }
}
