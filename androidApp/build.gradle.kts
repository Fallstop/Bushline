import java.net.URI
import java.util.Properties
import com.mikepenz.aboutlibraries.plugin.StrictMode
import java.util.regex.Pattern
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.aboutlibraries.android)
}

val nativeAvif = providers.gradleProperty("bushline.nativeAvif").map { it.toBooleanStrict() }.getOrElse(true)

val apiOrigin = providers.gradleProperty("bushline.apiOrigin").getOrElse("").trim().also { o ->
    if (o.isNotEmpty()) {
        val u = URI(o)
        require((u.scheme == "https" && !u.host.isNullOrBlank() && u.rawUserInfo == null &&
            u.rawPath.orEmpty().isEmpty() && u.rawQuery == null && u.rawFragment == null) || o == "http://127.0.0.1:8088")
    }
}

/** The website, whose privacy policy Google Play wants linked from inside the app. */
val site = providers.gradleProperty("bushline.site").getOrElse("").trim().also { require(it.isEmpty() || Regex("https://[a-z0-9.-]+").matches(it)) { "bushline.site is an https origin without a path" } }

// ---- Release build: version scheme, signing and R8 (docs/release.md) ----

// versionCode is MAJOR·MINOR·PATCH·BUILD in two-digit groups: 0.1.0 build 0 is 10000, build 3 is 10003.
val appVersion = providers.gradleProperty("bushline.version").get()
val appBuild = providers.gradleProperty("bushline.build").get().toInt()
val appVersionCode = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(appVersion)?.destructured
    ?.let { (major, minor, patch) ->
        require(minor.toInt() < 100 && patch.toInt() < 100 && appBuild in 0..99) { "bushline.version $appVersion build $appBuild is out of range" }
        ((major.toInt() * 100 + minor.toInt()) * 100 + patch.toInt()) * 100 + appBuild
    } ?: throw GradleException("bushline.version must be MAJOR.MINOR.PATCH, got '$appVersion'")

// Where this build is handed out (docs/stores.md). Only GitHub's contains the updater and the permission it needs:
// Google Play and F-Droid update apps themselves and take none that do so on their own.
val channelProperty = providers.gradleProperty("bushline.channel")
val channel = channelProperty.getOrElse("github").also { require(it in setOf("github", "play", "fdroid")) { "bushline.channel is github, play or fdroid, not '$it'" } }
val updates = channel == "github"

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
    testBuildType = providers.gradleProperty("bushline.testBuildType").getOrElse("debug").also {
        require(it in setOf("debug", "benchmark")) { "Use debug or benchmark for device tests" }
    }
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "nz.bushline.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "nz.bushline.app.BushlineTestRunner"
        testProguardFiles("proguard-android-test.pro")
        // Phones are arm64, and the Topo library can only be built for it. MapLibre's own package has three more ABIs.
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("boolean", "NATIVE_AVIF", nativeAvif.toString())
        buildConfigField("String", "API_ORIGIN", "\"$apiOrigin\"")
        buildConfigField("String", "SITE", "\"$site\"")
        buildConfigField("int", "BUILD", appBuild.toString())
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

    // Only an explicitly instrumented benchmark may fetch the loopback fixture server.
    if (testBuildType == "benchmark") {
        sourceSets.getByName("benchmark").res.srcDir("src/benchmarkFixture/res")
        buildTypes.getByName("benchmark").proguardFiles(
            layout.buildDirectory.file("generated/benchmarkTestHost/keep.pro"),
            "benchmark-test-host.pro",
        )
    }

    // The vector Topo library, built by tooling/topo/build.sh; like the MapLibre fork it stays out of git.
    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("build/native-topo/jniLibs"))
    // Both folders hold the same function, appUpdates(): one gives the updater, the other nothing.
    sourceSets.getByName("main").kotlin.srcDir(if (updates) "src/updates/kotlin" else "src/noUpdates/kotlin")
    if (updates) sourceSets.getByName("test").kotlin.srcDir("src/testUpdates/kotlin")
    // Optional national replay in the *test* APK. Production never embeds the guide.
    providers.gradleProperty("bushline.testAssets").orNull?.let {
        sourceSets.getByName("androidTest").assets.srcDir(rootProject.file(it))
    }

    buildFeatures { compose = true; buildConfig = true }
    // The dependency list that the plugin adds to an APK is encrypted for Google alone, and F-Droid refuses it.
    dependenciesInfo { includeInApk = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint {
        // -Pbushline.lintAbort=false writes the full report without failing, for triage.
        abortOnError = providers.gradleProperty("bushline.lintAbort").map { it.toBoolean() }.getOrElse(true)
        checkDependencies = false
        warningsAsErrors = false
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

if (updates) androidComponents.onVariants { it.sources.manifests.addStaticManifestFile("src/updates/AndroidManifest.xml") }

// GitHub and F-Droid hand out this very APK, so its libraries and code are compressed in it (docs/release.md). Google
// Play compresses what it delivers by itself, and other builds store both, as the plugin does unless told otherwise.
if (channel != "play") androidComponents.onVariants(androidComponents.selector().withBuildType("release")) {
    it.packaging.jniLibs.useLegacyPackaging = true
    it.packaging.dex.useLegacyPackaging = true
}

// MapLibre's C++ looks Java classes and their members up by names that are compiled into the library, so the classes
// named there stay whole and R8 may shrink the rest of the SDK (docs/release.md).
val mapLibre = if (nativeAvif) "nz.bushline.native:maplibre-android:13.7.1-bushline.6" else libs.maplibre.android.get().toString()
val mapLibreKeepRules = tasks.register("mapLibreKeepRules") {
    val aar: FileCollection = configurations.detachedConfiguration(dependencies.create("$mapLibre@aar"))
    val rules = layout.buildDirectory.file("generated/mapLibreKeepRules/keep.pro")
    inputs.files(aar)
    outputs.file(rules)
    doLast {
        val library = ZipFile(aar.singleFile).use { zip ->
            zip.getInputStream(zip.getEntry("jni/arm64-v8a/libmaplibre.so")).readBytes().toString(Charsets.ISO_8859_1)
        }
        val names = Regex("""org/maplibre/android/[\w/$]+""").findAll(library).map { it.value.replace('/', '.') }.toSortedSet()
        check("org.maplibre.android.maps.NativeMapView" in names) { "No Java class names in libmaplibre.so" }
        rules.get().asFile.writeText(names.joinToString("\n", postfix = "\n") { "-keep class $it { *; }" })
    }
}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
    if (variant.isMinifyEnabled) variant.proguardFiles.add(layout.file(mapLibreKeepRules.map { it.outputs.files.singleFile }))
}

// Instrumentation is a separate R8 graph. Preserve just the host ABI its bytecode references.
// The test-only host rules also cover overrides in subclasses absent from this graph.
if (android.testBuildType == "benchmark") {
    fun runtimeClasses(name: String) = provider {
        configurations.getByName(name).incoming.artifactView {
            attributes.attribute(org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
        }.files
    }
    val hostRuntime = files(runtimeClasses("benchmarkRuntimeClasspath"))
    val testRuntime = files(runtimeClasses("benchmarkAndroidTestRuntimeClasspath"))
    val bootClasspath = androidComponents.sdkComponents.bootClasspath
    val hostClasses = layout.buildDirectory.file("intermediates/compile_app_classes_jar/benchmark/bundleBenchmarkClassesToCompileJar/classes.jar")
    val testClasses = tasks.register<Zip>("packageBenchmarkTestHostReferences") {
        dependsOn("compileBenchmarkAndroidTestKotlin", "compileBenchmarkAndroidTestJavaWithJavac")
        from(layout.buildDirectory.dir("intermediates/built_in_kotlinc/benchmarkAndroidTest/compileBenchmarkAndroidTestKotlin/classes"))
        from(layout.buildDirectory.dir("intermediates/javac/benchmarkAndroidTest/compileBenchmarkAndroidTestJavaWithJavac/classes"))
        include("**/*.class")
        destinationDirectory = layout.buildDirectory.dir("generated/benchmarkTestHost")
        archiveFileName = "test-classes.jar"
    }
    val rawRules = layout.buildDirectory.file("generated/benchmarkTestHost/traced.pro")
    val keepRules = layout.buildDirectory.file("generated/benchmarkTestHost/keep.pro")
    val trace = tasks.register<JavaExec>("traceBenchmarkTestHostReferences") {
        dependsOn(testClasses, "bundleBenchmarkClassesToCompileJar")
        inputs.files(hostRuntime, testRuntime, hostClasses, testClasses.flatMap { it.archiveFile })
        inputs.files(bootClasspath)
        outputs.file(rawRules)
        outputs.file(keepRules)
        // Use the same R8 bundled with the pinned Android Gradle plugin.
        classpath = files(com.android.tools.r8.tracereferences.TraceReferences::class.java.protectionDomain.codeSource.location)
        mainClass = "com.android.tools.r8.tracereferences.TraceReferences"
        doFirst {
            val sources = (testRuntime.files - hostRuntime.files) + testClasses.get().archiveFile.get().asFile
            val targets = hostRuntime.files + hostClasses.get().asFile
            setArgs(buildList {
                addAll(listOf("--keep-rules", "--allowobfuscation", "--output", rawRules.get().asFile.absolutePath))
                // Optional test integrations have references absent from both APKs; they aren't host ABI.
                addAll(listOf("--map-diagnostics:MissingDefinitionsDiagnostic", "error", "warning"))
                bootClasspath.get().forEach { addAll(listOf("--lib", it.asFile.absolutePath)) }
                sources.forEach { addAll(listOf("--source", it.absolutePath)) }
                targets.forEach { addAll(listOf("--target", it.absolutePath)) }
            })
        }
        doLast {
            // Keep optimizing and renaming classes, including package-private
            // superclass chains. R8 can synthesize forwarding methods whose
            // names do not survive applying the mapping to a separate APK.
            // Keep member names only at the traced boundary between the APKs.
            val rules = rawRules.get().asFile.readText()
            val keep = "-keep,allowobfuscation "
            keepRules.get().asFile.writeText(
                rules.replace(keep, "-keep,allowobfuscation,allowoptimization ") + "\n" +
                    rules.replace(keep, "-keepclassmembers,allowoptimization ")
            )
        }
    }
    tasks.matching {
        it.name == "minifyBenchmarkWithR8" || (it.name.contains("Benchmark") && it.name.contains("Lint", ignoreCase = true))
    }.configureEach { dependsOn(trace) }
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
        allowedLicenses.addAll("Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "MPL-2.0")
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
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(mapLibre)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.telephoto.zoomable)
    implementation(libs.pebblekit)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
    if (android.testBuildType == "benchmark") {
        // Compose rules launch ComponentActivity in the target package.
        add("benchmarkImplementation", libs.compose.ui.test.manifest)
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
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
        if ((releaseSigning != null || injectedSigning) && site.isEmpty()) throw GradleException("A signed release needs -Pbushline.site=https://… for its privacy policy")
        // Without the library there is no Topo map. A folder that holds more than it is from an older recipe, whose library does not match.
        val topoLibraries = rootProject.file("build/native-topo/jniLibs/arm64-v8a").list().orEmpty().toList()
        if (!allowUnsignedRelease && topoLibraries != listOf("libbushline_topo.so")) throw GradleException("Build the Topo library first: tooling/topo/build.sh")
        // A build that went to the wrong place would never update, or be refused for updating itself.
        if (!channelProperty.isPresent && !allowUnsignedRelease) throw GradleException("A release needs -Pbushline.channel=github, play or fdroid (see docs/stores.md)")
        if (updates && releaseTasks.any { it.name == "signReleaseBundle" } && !allowUnsignedRelease) throw GradleException("A bundle is for Google Play: use -Pbushline.channel=play")
    }
}
