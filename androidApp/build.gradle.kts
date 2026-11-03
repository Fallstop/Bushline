import groovy.json.JsonSlurper
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import com.mikepenz.aboutlibraries.plugin.StrictMode
import java.util.regex.Pattern
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.aboutlibraries.android)
}

val apiOrigin = providers.gradleProperty("bushline.apiOrigin").getOrElse("").trim().also { o ->
    if (o.isNotEmpty()) {
        val u = URI(o)
        require((u.scheme == "https" && !u.host.isNullOrBlank() && u.rawUserInfo == null &&
            u.rawPath.orEmpty().isEmpty() && u.rawQuery == null && u.rawFragment == null) || o == "http://127.0.0.1:8088")
    }
}

// ---- Release build: version scheme, signing and R8 (docs/release.md) ----

// versionCode is MAJOR·MINOR·PATCH·BUILD in two-digit groups: 0.1.0 build 0 is 10000, build 3 is 10003.
val appVersion = providers.gradleProperty("bushline.version").get()
val appBuild = providers.gradleProperty("bushline.build").getOrElse("0").toInt()
val appVersionCode = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(appVersion)?.destructured
    ?.let { (major, minor, patch) ->
        require(minor.toInt() < 100 && patch.toInt() < 100 && appBuild in 0..99) { "bushline.version $appVersion build $appBuild is out of range" }
        ((major.toInt() * 100 + minor.toInt()) * 100 + patch.toInt()) * 100 + appBuild
    } ?: throw GradleException("bushline.version must be MAJOR.MINOR.PATCH, got '$appVersion'")

/** Release signing from environment variables, else an ignored properties file; never from the repository. */
val signingFile = rootProject.file(providers.gradleProperty("bushline.signingFile").getOrElse("release-signing.properties"))
val signingProps = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use(::load) }
fun env(name: String) = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
fun prop(key: String) = signingProps.getProperty(key)?.takeIf { it.isNotBlank() }
fun signing(key: String, envName: String): String? = env(envName) ?: prop(key)
val releaseStore = env("BUSHLINE_KEYSTORE")?.let(rootProject::file) ?: prop("storeFile")?.let { signingFile.parentFile.resolve(it) }
val releaseSigning = listOf(
    signing("storePassword", "BUSHLINE_KEYSTORE_PASSWORD"),
    signing("keyAlias", "BUSHLINE_KEY_ALIAS"),
    signing("keyPassword", "BUSHLINE_KEY_PASSWORD"),
).takeIf { releaseStore != null && it.all { v -> v != null } }?.map { it!! }
// Android Studio's "Generate Signed Bundle / APK" passes its own key this way.
val injectedSigning = providers.gradleProperty("android.injected.signing.store.file").isPresent
val allowUnsignedRelease = providers.gradleProperty("bushline.allowUnsignedRelease").map { it.toBoolean() }.getOrElse(false)

android {
    namespace = "nz.bushline.app"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "nz.bushline.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // minSdk 36 phones are 64-bit; x86_64 keeps the emulators. Each 32-bit renderer is another 10-13 MB.
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
        buildConfigField("String", "API_ORIGIN", "\"$apiOrigin\"")
    }

    signingConfigs {
        if (releaseSigning != null) create("release") {
            storeFile = releaseStore
            storePassword = releaseSigning[0]
            keyAlias = releaseSigning[1]
            keyPassword = releaseSigning[2]
        }
    }
    buildTypes {
        debug { versionNameSuffix = "-debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // Release code and shrinking under the debug key and its own id, so it installs beside a phone's debug app.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".bench"
            versionNameSuffix = "-bench"
            matchingFallbacks += "release"
        }
    }

    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    // Pack archives are copied out to private storage; storing them uncompressed avoids inflating twice.
    androidResources { noCompress += listOf("pmtiles") }
    lint {
        // -Pbushline.lintAbort=false writes the full report without failing, for triage.
        abortOnError = providers.gradleProperty("bushline.lintAbort").map { it.toBoolean() }.getOrElse(true)
        checkDependencies = false
        warningsAsErrors = false
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

// Open-source notices (res/raw/aboutlibraries.json) are generated from the resolved dependencies of each variant.
aboutLibraries {
    library {
        exclusionPatterns.add(Pattern.compile(".*-bom"))
        requireLicense = true
    }
    license {
        // Any other licence fails the build until its notices are reviewed. BSD and MIT texts are templates, so each
        // such library also needs its real copyright notice vendored under assets/notices (docs/release.md).
        strictMode = StrictMode.FAIL
        // MPL-2.0 is here for the Public Suffix List that OkHttp embeds (its POM only declares Apache-2.0); adding it
        // brings the licence text into the JSON for the notices page.
        allowedLicenses.addAll("Apache-2.0", "BSD-2-Clause", "MPL-2.0")
        additionalLicenses.add("MPL-2.0")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
}

dependencies {
    implementation(project(":shared"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.maplibre.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

/**
 * Stages the Anchorage fixture into generated assets after checking every object's size and
 * SHA-256 against the committed manifest. Objects come from data/anchorage/objects
 * (restore with scripts/fetch-fixture.sh). Missing objects fail the build unless
 * -Pbushline.allowMissingFixture=true, which builds an app that honestly reports no pack.
 */
abstract class StageFixtureTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val manifest: RegularFileProperty
    @get:Internal abstract val repoRoot: DirectoryProperty
    @get:Input abstract val allowMissing: Property<Boolean>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun stage() {
        val out = outputDir.get().asFile.resolve("packs/anchorage")
        outputDir.get().asFile.deleteRecursively()
        @Suppress("UNCHECKED_CAST")
        val m = JsonSlurper().parse(manifest.get().asFile) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val components = m["components"] as List<Map<String, Any?>>
        val missing = components.filter { !repoRoot.get().asFile.resolve(it["localPath"] as String).isFile }
        if (missing.isNotEmpty()) {
            val msg = "Fixture objects missing (${missing.joinToString { it["id"] as String }}). Run scripts/fetch-fixture.sh."
            if (allowMissing.get()) { logger.warn("$msg Building without a bundled pack."); return }
            throw GradleException(msg)
        }
        out.resolve("objects").mkdirs()
        for (c in components) {
            val src = repoRoot.get().asFile.resolve(c["localPath"] as String)
            val expectedBytes = (c["bytes"] as Number).toLong()
            val expectedSha = c["sha256"] as String
            if (src.length() != expectedBytes) throw GradleException("${c["id"]}: ${src.length()} bytes, manifest says $expectedBytes")
            val digest = MessageDigest.getInstance("SHA-256")
            src.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expectedSha) throw GradleException("${c["id"]}: SHA-256 $actual, manifest says $expectedSha")
            src.copyTo(out.resolve("objects/${src.name}"), overwrite = true)
        }
        manifest.get().asFile.copyTo(out.resolve("manifest.json"), overwrite = true)
    }
}

val stageFixture = tasks.register<StageFixtureTask>("stageAnchorageFixture") {
    manifest.set(rootProject.layout.projectDirectory.file("data/anchorage/manifest.json"))
    repoRoot.set(rootProject.layout.projectDirectory)
    allowMissing.set(providers.gradleProperty("bushline.allowMissingFixture").map { it.toBoolean() }.orElse(false))
    outputDir.set(layout.buildDirectory.dir("generated/fixtureAssets"))
    // Object files are inputs too; their names are content hashes, so any change is visible.
    inputs.dir(rootProject.layout.projectDirectory.dir("data/anchorage/objects")).optional().withPathSensitivity(PathSensitivity.RELATIVE)
}

/**
 * Stages the bounded aerial imagery pack (data/native-imagery, built by tooling/native-imagery/run.sh)
 * after checking its size and SHA-256 against the committed manifest. The object is a local build
 * input: without it the APK is built without imagery and says so, unless -Pbushline.requireImagery=true.
 */
abstract class StageImageryTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val manifest: RegularFileProperty
    @get:Internal abstract val repoRoot: DirectoryProperty
    @get:Input abstract val required: Property<Boolean>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun stage() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        @Suppress("UNCHECKED_CAST")
        val obj = (JsonSlurper().parse(manifest.get().asFile) as Map<String, Any?>)["object"] as Map<String, Any?>
        val src = repoRoot.get().asFile.resolve(obj["localPath"] as String)
        if (!src.isFile) {
            val msg = "Imagery pack missing ($src). Run tooling/native-imagery/run.sh --restore."
            if (required.get()) throw GradleException(msg)
            logger.warn("$msg Building without aerial imagery."); return
        }
        val expectedSha = obj["sha256"] as String
        if (src.length() != (obj["bytes"] as Number).toLong()) throw GradleException("Imagery pack: ${src.length()} bytes, manifest says ${obj["bytes"]}")
        val digest = MessageDigest.getInstance("SHA-256")
        src.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expectedSha) throw GradleException("Imagery pack: SHA-256 $actual, manifest says $expectedSha")
        out.resolve("imagery").mkdirs()
        src.copyTo(out.resolve("imagery/$expectedSha.pmtiles"), overwrite = true)
        manifest.get().asFile.copyTo(out.resolve("imagery/manifest.json"), overwrite = true)
    }
}

val stageImagery = tasks.register<StageImageryTask>("stageNativeImagery") {
    manifest.set(rootProject.layout.projectDirectory.file("data/native-imagery/manifest.json"))
    repoRoot.set(rootProject.layout.projectDirectory)
    required.set(providers.gradleProperty("bushline.requireImagery").map { it.toBoolean() }.orElse(false))
    outputDir.set(layout.buildDirectory.dir("generated/imageryAssets"))
    inputs.dir(rootProject.layout.projectDirectory.dir("data/native-imagery/objects")).optional().withPathSensitivity(PathSensitivity.RELATIVE)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(stageFixture, StageFixtureTask::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(stageImagery, StageImageryTask::outputDir)
    }
}

gradle.taskGraph.whenReady {
    val releaseTasks = allTasks.filter { it.project == project && it.name.contains("Release") }
    // Benchmark builds run release code without the debug-only loopback cleartext exception.
    if (releaseTasks.isNotEmpty() || allTasks.any { it.project == project && it.name.contains("Benchmark") }) {
        require(apiOrigin.isEmpty() || apiOrigin.startsWith("https://")) { "Release and benchmark API origins require HTTPS" }
    }
    if (releaseTasks.any { it.name in setOf("packageRelease", "signReleaseBundle", "packageReleaseUniversalApk") }) {
        if (releaseSigning == null && !injectedSigning && !allowUnsignedRelease) throw GradleException(
            "Release signing is not configured. Set BUSHLINE_KEYSTORE, BUSHLINE_KEYSTORE_PASSWORD, BUSHLINE_KEY_ALIAS and " +
                "BUSHLINE_KEY_PASSWORD, or write them to ${signingFile.name} (see docs/release.md). " +
                "-Pbushline.allowUnsignedRelease=true builds an unsigned, uninstallable APK for checks only.")
        if (releaseSigning != null && !releaseStore!!.isFile) throw GradleException("Release keystore not found: $releaseStore")
        if ((releaseSigning != null || injectedSigning) && apiOrigin.isEmpty()) throw GradleException("A signed release needs -Pbushline.apiOrigin=https://…")
    }
}
