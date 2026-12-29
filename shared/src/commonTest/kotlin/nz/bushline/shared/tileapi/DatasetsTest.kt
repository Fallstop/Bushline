package nz.bushline.shared.tileapi

import kotlin.test.*

class DatasetsTest {
    private val h = "a".repeat(64)
    private val c = "c".repeat(64)
    private val layer = """{"id":"aerial","url":"/v1/r/r1/layers/aerial.json","sha256":"$h","bytes":12}"""
    private fun release(datasets: String?) = ("""{"schemaVersion":1,"release":"r1","published":"2026-11-01T00:00:00Z","retained":[],"layers":[$layer]""" +
        (datasets?.let { ""","datasets":$it""" } ?: "") + "}").encodeToByteArray()
    private val source = """{"id":"doc-tracks","title":"DOC Tracks","licensors":["DOC"],"producers":[],"licence":"CC-BY-4.0","licenceUrl":"https://creativecommons.org/licenses/by/4.0/","acquiredAt":"2026-11-03T06:11:03Z"}"""
    private fun file(id: String = "tracks", url: String = "/v1/o/$h.geojson.gz", format: String = "geojson", content: Long = 90) =
        """{"id":"$id","format":"$format","compression":"gzip","url":"$url","sha256":"$h","bytes":20,"content":{"sha256":"$c","bytes":$content},"features":3}"""
    private fun descriptor(files: String = "[${file()}]", sources: String = "[$source]", date: String = "2026-11-03", attribution: String = "© Crown copyright, DOC") =
        """{"schemaVersion":1,"id":"doc","name":"DOC","snapshotDate":"$date","attribution":"$attribution","files":$files,"sources":$sources}""".encodeToByteArray()

    @Test fun releaseListsDatasetsOnlyWhenPresent() {
        assertEquals(emptyList(), Release.parse(release(null)).datasets)
        val r = Release.parse(release("""[{"id":"doc","url":"/v1/r/r1/datasets/doc.json","sha256":"$h","bytes":300}]"""))
        assertEquals(listOf("doc"), r.datasets.map { it.id })
        assertEquals(Blob(h, 300), r.datasets.single().json.blob)
        val bad = listOf(
            """[{"id":"doc","url":"/v1/r/r2/datasets/doc.json","sha256":"$h","bytes":300}]""",
            """[{"id":"DOC","url":"/v1/r/r1/datasets/DOC.json","sha256":"$h","bytes":300}]""",
            """[{"id":"doc","url":"/v1/r/r1/datasets/doc.json","sha256":"$h","bytes":${JSON_LIMIT + 1}}]""",
            """[{"id":"doc","url":"/v1/r/r1/datasets/doc.json","sha256":"$h","bytes":3},{"id":"doc","url":"/v1/r/r1/datasets/doc.json","sha256":"$h","bytes":3}]""",
            """{"id":"doc"}""",
        )
        bad.forEach { assertFails(it) { Release.parse(release(it)) } }
    }

    @Test fun descriptorCarriesFilesProvenanceAndRevision() {
        val d = Dataset.parse(descriptor("[${file()},${file("huts")}]"), "doc", c)
        assertEquals(listOf("tracks", "huts"), d.files.map { it.id })
        assertEquals("/v1/o/$h.geojson.gz", d.file("tracks")!!.url)
        assertEquals("/v1/o/$c.geojson.zst", d.file("tracks")!!.zstdUrl)
        assertEquals(Blob(c, 90), d.file("huts")!!.content)
        assertEquals(setOf("doc-tracks"), d.sourceIds)
        assertEquals(c, d.revision)
        assertEquals("2026-11-03", d.snapshotDate)
        assertEquals("2026-11-03T06:11:03Z", d.original.getValue("sources").toString().substringAfter("acquiredAt\":\"").take(20))
    }

    @Test fun descriptorRejectsWhatTheServerRejects() {
        val bad = listOf(
            descriptor("[]"),
            descriptor("[${file()},${file()}]"),
            descriptor("[${file(url = "/v1/o/$h.pmtiles")}]"),
            descriptor("[${file(format = "csv")}]"),
            descriptor("[${file(content = DATASET_CONTENT_LIMIT + 1)}]"),
            descriptor("[${file(content = 0)}]"),
            descriptor(sources = "[]"),
            descriptor(sources = "[${source.replace("https://", "http://")}]"),
            descriptor(date = "2026-02-30"),
            descriptor(attribution = " "),
            descriptor().decodeToString().replace("\"schemaVersion\":1", "\"schemaVersion\":2").encodeToByteArray(),
        )
        bad.forEachIndexed { i, b -> assertFails("case $i") { Dataset.parse(b, "doc", c) } }
        assertFails { Dataset.parse(descriptor(), "huts", c) }
        assertFails { Dataset.parse(descriptor(), "doc", "short") }
    }
}
