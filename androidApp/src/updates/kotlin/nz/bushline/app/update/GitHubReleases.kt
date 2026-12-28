package nz.bushline.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Bushline's newest release on GitHub. Pre-releases are not offered: GitHub does not count them as the latest. */
internal class GitHubReleases(
    private val http: () -> OkHttpClient,
    private val latest: String = "https://api.github.com/repos/$REPOSITORY/releases/latest",
    private val files: String = "https://github.com/$REPOSITORY/releases/download/",
) {
    fun latest(): AppRelease {
        val request = Request.Builder().url(latest).header("Accept", "application/vnd.github+json").build()
        http().newCall(request).execute().use { r ->
            if (r.code != 200) throw IOException("HTTP ${r.code}")
            val bytes = r.body!!.byteStream().readNBytes(LIMIT + 1)
            if (bytes.size > LIMIT) throw IOException("Release larger than $LIMIT bytes")
            return parse(bytes.decodeToString())
        }
    }

    /** Fails on anything but a release with one APK and its checksum, whose files are where Bushline's are. */
    fun parse(json: String): AppRelease = try {
        val release = Json.parseToJsonElement(json).jsonObject
        val (major, minor, patch, build) = TAG.matchEntire(release.text("tag_name"))!!.destructured
        val apk = release.getValue("assets").jsonArray.map { it.jsonObject }.single { it.text("name").endsWith(".apk") }
        AppRelease(
            version = "$major.$minor.$patch", build = build.toInt(),
            // As versionCode is made in androidApp/build.gradle.kts.
            code = ((major.toInt() * 100 + minor.toInt()) * 100 + patch.toInt()) * 100 + build.toInt(),
            url = apk.text("browser_download_url").also { require(it.startsWith(files)) },
            bytes = apk.getValue("size").jsonPrimitive.long.also { require(it in 1..MAX_APK) },
            sha256 = SHA.matchEntire(apk.text("digest"))!!.groupValues[1],
            page = release.text("html_url").also { require(it.startsWith("https://")) },
        )
    } catch (e: RuntimeException) {
        throw IOException("Not a release of Bushline", e)
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private companion object {
        const val REPOSITORY = "Fallstop/Bushline"
        const val LIMIT = 1 shl 20
        const val MAX_APK = 512L shl 20
        val TAG = Regex("""v(\d{1,2})\.(\d{1,2})\.(\d{1,2})-build\.(\d{1,2})""")
        val SHA = Regex("sha256:([0-9a-f]{64})")
    }
}
