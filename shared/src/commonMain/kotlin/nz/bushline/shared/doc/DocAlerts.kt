package nz.bushline.shared.doc

/**
 * DOC's alerts as served live at `/v1/live/doc-alerts.json`, outside releases: [checkedAt] is the last
 * time the server checked DOC (UTC ISO), and [byId] replaces a release's alerts wholesale.
 */
data class LiveAlerts(val checkedAt: String, val attribution: String?, val byId: Map<String, GuideAlerts>)

/** Reads DOC alert features: a release's `guide-alerts` file, or the live alerts body around the same features. */
object DocAlertFiles {
    /** Current alerts by hut, campsite or walk id, from a release's `guide-alerts` FeatureCollection. */
    fun release(bytes: ByteArray): Map<String, GuideAlerts> {
        val r = JsonBytes(bytes)
        var out: Map<String, GuideAlerts> = emptyMap()
        r.obj { key -> if (key == "features") out = features(r) else r.skip() }
        return out
    }

    /** The live body (live-alerts contract: `schemaVersion` 1, `dataset` "doc-guide", `checkedAt`); anything else throws. */
    fun live(bytes: ByteArray): LiveAlerts {
        val r = JsonBytes(bytes)
        var schema: String? = null; var dataset: String? = null; var checkedAt: String? = null; var attribution: String? = null
        var byId: Map<String, GuideAlerts>? = null
        r.obj { key ->
            when (key) {
                "schemaVersion" -> schema = r.textOrSkip()
                "dataset" -> dataset = r.textOrSkip()
                "checkedAt" -> checkedAt = r.textOrSkip()
                "attribution" -> attribution = r.textOrSkip()
                "features" -> byId = features(r)
                else -> r.skip()
            }
        }
        if (r.peek() != -1) r.fail("text after the alerts")
        require(schema == "1") { "Live alerts schemaVersion $schema" }
        require(dataset == "doc-guide") { "Live alerts for dataset $dataset" }
        val checked = requireNotNull(checkedAt?.takeIf { ISO.matches(it) }) { "Live alerts have no checkedAt" }
        return LiveAlerts(checked, attribution, requireNotNull(byId) { "Live alerts have no features" })
    }

    private val ISO = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z")

    private fun features(r: JsonBytes): Map<String, GuideAlerts> {
        val out = LinkedHashMap<String, GuideAlerts>()
        DocGuideFiles.list(r) {
            var id: String? = null
            var fetchedAt: String? = null
            var alerts: List<GuideAlert> = emptyList()
            r.obj { k ->
                when (k) {
                    "id" -> id = r.textOrSkip()
                    "properties" -> r.obj { p ->
                        when (p) {
                            "alerts" -> alerts = DocGuideFiles.list(r) { alert(r) }.filterNotNull()
                            "fetchedAt" -> fetchedAt = r.textOrSkip()
                            else -> r.skip()
                        }
                    }
                    else -> r.skip()
                }
            }
            id?.takeIf { alerts.isNotEmpty() }?.let { out[it] = GuideAlerts(fetchedAt, alerts) }
        }
        return out
    }

    private fun alert(r: JsonBytes): GuideAlert? {
        var date: String? = null; var heading: String? = null; var blocks = emptyList<GuideBlock>(); var links = emptyList<GuideLink>()
        r.obj { k ->
            when (k) {
                "date" -> date = r.textOrSkip()
                "heading" -> heading = r.textOrSkip()
                "blocks" -> blocks = DocGuideFiles.blocks(r)
                "links" -> links = DocGuideFiles.list(r) { link(r) }.filterNotNull()
                else -> r.skip()
            }
        }
        return heading?.let { GuideAlert(date, it, blocks, links) }
    }

    /** `{text, url}`; only https links are kept, so an alert can never open anything else. */
    private fun link(r: JsonBytes): GuideLink? {
        if (r.peek() != '{'.code) { r.skip(); return null }
        var text: String? = null; var url: String? = null
        r.obj { k -> when (k) { "text" -> text = r.textOrSkip(); "url" -> url = r.textOrSkip(); else -> r.skip() } }
        val u = url?.takeIf { it.startsWith("https://") && it.none(Char::isWhitespace) } ?: return null
        return GuideLink(text?.ifBlank { null } ?: u, u)
    }
}
