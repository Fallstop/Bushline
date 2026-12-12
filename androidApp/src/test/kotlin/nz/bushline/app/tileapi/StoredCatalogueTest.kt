package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class StoredCatalogueTest {
    @Test fun canonicalAndGeneralEnvelopeRecoverTheSameBytes() {
        val random = Random(1884)
        val alphabet = "Kepler/Taupō 平地 · \\\".,:[]{}"
        fun text() = buildString { repeat(random.nextInt(300)) { append(alphabet.random(random)) } }
        repeat(140) { i ->
            val pointer = text()
            val components = List(i % 7) { text() to text() }
            val datasets = (0 until (i % 4)).associate { "doc-$it" to text() }
            val catalogue = buildJsonObject {
                put("pointer", pointer)
                putJsonArray("layers") {
                    for ((layer, cells) in components) add(buildJsonObject { put("layer", layer); put("cells", cells) })
                }
                putJsonArray("datasets") {
                    for ((id, data) in datasets) add(buildJsonObject { put("id", id); put("descriptor", data) })
                }
            }.toString()
            for (raw in listOf(catalogue, " \n$catalogue ", catalogue.replace("ō","\\u014d"))) {
                val opened = StoredCatalogue.read(raw.encodeToByteArray())
                assertArrayEquals(pointer.encodeToByteArray(), opened.pointer)
                assertEquals(components, opened.layers.map { it.descriptor.decodeToString() to it.cells.decodeToString() })
                assertEquals(datasets, opened.datasets.mapValues { it.value.decodeToString() })
            }
        }
    }

    @Test fun missingOptionalFieldsEscapesAndNewKeysRemainReadable() {
        val old = """{"layers":[],"unknown":{"json":true},"pointer":"K\u014dwhai\nHut"}"""
        val opened = StoredCatalogue.read(old.encodeToByteArray())
        assertEquals("Kōwhai\nHut", opened.pointer.decodeToString())
        assertTrue(opened.layers.isEmpty())
        assertTrue(opened.datasets.isEmpty())
    }

    @Test fun corruptAndTruncatedEnvelopesDoNotYieldPartialCatalogues() {
        val raw = """{"pointer":"{}","layers":[{"layer":"X","cells":"Y"}],"datasets":[{"id":"doc","descriptor":"ZZ"}]}""".encodeToByteArray()
        for (n in 0 until raw.size) assertTrue(runCatching { StoredCatalogue.read(raw.copyOf(n)) }.isFailure)
        assertTrue(runCatching { StoredCatalogue.read(raw + 'x'.code.toByte()) }.isFailure)
        val invalid = raw.copyOf().apply { this[indexOf('Z'.code.toByte())] = 0xff.toByte() }
        assertTrue(runCatching { StoredCatalogue.read(invalid) }.isFailure)
    }
}
