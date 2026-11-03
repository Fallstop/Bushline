package nz.bushline.app.notices

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

data class NoticeLibrary(val id: String, val name: String, val version: String, val licenceIds: List<String>)

data class NoticeLicence(val id: String, val name: String, val text: String)

/** Third-party libraries in this build, grouped by licence; generated at build time from the resolved dependencies. */
data class Notices(val libraries: List<NoticeLibrary>, val licences: Map<String, NoticeLicence>) {
    /** Licence id to its libraries, most-used licence first, libraries by name. */
    fun byLicence(): List<Pair<NoticeLicence, List<NoticeLibrary>>> =
        libraries.flatMap { lib -> lib.licenceIds.map { it to lib } }
            .groupBy({ it.first }, { it.second })
            .map { (id, libs) -> (licences[id] ?: NoticeLicence(id, id, "")) to libs.sortedBy { it.name.lowercase() } }
            .sortedWith(compareByDescending<Pair<NoticeLicence, List<NoticeLibrary>>> { it.second.size }.thenBy { it.first.name })

    companion object {
        /** Parses the AboutLibraries plugin's JSON (res/raw/aboutlibraries.json). */
        fun parse(json: String): Notices {
            val root = Json.parseToJsonElement(json).jsonObject
            val libraries = root["libraries"]?.jsonArray.orEmpty().map { it.jsonObject }.map { o ->
                val id = o.string("uniqueId") ?: error("library without uniqueId")
                NoticeLibrary(
                    id = id,
                    name = o.string("name")?.takeIf { it.isNotBlank() } ?: id,
                    version = o.string("artifactVersion").orEmpty(),
                    licenceIds = (o["licenses"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                )
            }
            val licences = (root["licenses"] as? JsonObject).orEmpty().mapValues { (id, v) ->
                val o = v.jsonObject
                NoticeLicence(id, o.string("name") ?: id, spdxPlain(o.string("content").orEmpty()))
            }
            return Notices(libraries.sortedBy { it.name.lowercase() }, licences)
        }

        private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

        /** SPDX templates mark replaceable text as <<var;name=…;original=TEXT;match=…>>; show the original wording. */
        private val SPDX_VAR = Regex("""<<var;.*?original=(.*?);match=.*?>>""")
        private val SPDX_MARK = Regex("""<<(beginOptional|endOptional)[^>]*>>""")
        internal fun spdxPlain(text: String) = text.replace(SPDX_VAR) { it.groupValues[1].trim() }.replace(SPDX_MARK, "")
    }
}
