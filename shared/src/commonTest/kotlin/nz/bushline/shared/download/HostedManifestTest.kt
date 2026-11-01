package nz.bushline.shared.download

import kotlin.test.*

class HostedManifestTest {
    private val hash = "a".repeat(64)
    private val common = """"id":"vector","format":"pmtiles","sha256":"$hash","bytes":42,"coverage":{"complete":false}"""
    private val fixture = """{"manifestVersion":1,"packId":"nz-test","revision":"r1","coverageLabel":"Partial",
        "bbox":[173,-41,174,-40],"integrationReady":false,"dependencies":{"status":"missing"},
        "sourceHashes":{"upstream":"original"},"components":[{$common,"localPath":"historic/source.pmtiles"}]}"""
    private val text = """{"schemaVersion":1,"packId":"nz-test","revision":"r1","fixtureManifestSha256":"$hash",
        "fixture":$fixture,"components":[{$common,"url":"/objects/$hash.pmtiles"}],
        "delivery":{"mode":"same-origin-objects","hosted":true}}"""
    private fun parse(value: String = text) = HostedManifest.parse(value.encodeToByteArray())

    @Test fun preservesRawAndSourceMetadataWithoutConflatingReadiness() {
        val manifest = parse()
        assertEquals(text, manifest.originalJson)
        assertTrue(manifest.sourceManifestJson.contains("sourceHashes"))
        assertTrue(manifest.sourceManifestJson.contains("coverage"))
        assertFalse(manifest.nativeRenderReady)
        assertFalse(manifest.publisherIntegrationReady)
        assertEquals(42, manifest.totalUniqueBytes)
    }

    @Test fun boundsAndStrictUtf8() {
        assertFails { HostedManifest.parse(ByteArray(METADATA_LIMIT + 1)) }
        assertFails { HostedManifest.parse(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertFails { HostedManifest.parse(("[".repeat(65) + "0" + "]".repeat(65)).encodeToByteArray()) }
        assertFails { parse(text.replace("[173,-41,174,-40]", "[173,-100,174,-40]")) }
    }

    @Test fun unsafePathsAndIdentities() {
        for (id in listOf("../escape", ".", "..", "x/y", "%2f", "UPPER", "a".repeat(97))) {
            assertFails { requireIdentity(id) }
        }
        for (url in listOf("https://evil/objects/$hash.pmtiles", "//evil/x", "/objects/$hash.pmtiles?x=1", "/objects/$hash.exe")) {
            assertFails { ObjectRef(url, hash, 42) }
        }
        assertFails { ObjectRef("/objects/$hash.pmtiles", hash, -1) }
        assertFails { ObjectRef("/objects/$hash.pmtiles", hash, OBJECT_LIMIT + 1) }
    }

    @Test fun rejectsContradictionsAndUnsupportedSchemas() {
        assertFails { parse(text.replace("\"schemaVersion\":1", "\"schemaVersion\":2")) }
        assertFails { parse(text.replace("\"manifestVersion\":1", "\"manifestVersion\":2")) }
        assertFails { parse(text.replace("\"integrationReady\":false", "\"integrationReady\":true")) }
        assertFails { parse(text.replace("\"bytes\":42", "\"bytes\":42.5")) }
        assertFails { parse(text.replace("\"bytes\":42", "\"bytes\":\"42\"")) }
        assertFails { parse(text.replace("\"url\":\"/objects/$hash.pmtiles\"", "\"url\":\"/objects/$hash.json\"")) }
        assertFails { parse(text.replace("\"url\":", "\"localPath\":\"x\",\"url\":")) }
        assertFails { parse(text.replace("\"localPath\":\"historic/source.pmtiles\"", "\"bytes\":41,\"localPath\":\"x\"")) }
    }

    @Test fun catalogueValidatesAllowlistAndUniqueRevisions() {
        val pack = """{"packId":"nz-test","revision":"r1","url":"/v1/packs/nz-test/r1/manifest.json","sha256":"$hash","bytes":100}"""
        val obj = """{"url":"/objects/$hash.pmtiles","sha256":"$hash","bytes":42}"""
        val catalogue = """{"schemaVersion":1,"packs":[$pack],"objects":[$obj]}"""
        HostedCatalogue.parse(catalogue.encodeToByteArray()).validate(parse())
        assertFails { HostedCatalogue.parse(catalogue.replace("[$pack]", "[$pack,$pack]").encodeToByteArray()) }
        assertFails { HostedCatalogue.parse(catalogue.replace("[$obj]", "[]").encodeToByteArray()).validate(parse()) }
        assertFails { HostedCatalogue.parse(catalogue.replace("\"bytes\":100", "\"bytes\":262145").encodeToByteArray()) }
    }
}
