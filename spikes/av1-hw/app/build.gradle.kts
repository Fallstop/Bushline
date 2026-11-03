/** Benchmark tiles are packed as assets from an ignored directory outside the repository (tools/fetch_tiles.py). */
val tiles = providers.gradleProperty("av1bench.tiles")
    .getOrElse(System.getProperty("user.home") + "/.cache/bushline-av1/tiles")

plugins {
    id("com.android.application")
}

android {
    namespace = "nz.bushline.av1bench"
    compileSdk = 37
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "nz.bushline.av1bench"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1-spike"
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        // Measurements use release: not debuggable, so ART and JNI run as in a shipped app. Signed with the debug key.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    sourceSets.getByName("main").assets.directories += tiles
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Same renderer and HTTP client versions as androidApp.
    implementation("org.maplibre.gl:android-sdk:13.7.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
