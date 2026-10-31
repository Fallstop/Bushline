import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Measurement experiment, off by default: drop WorldWind runtime modules this spike never exercises, plus the
 * unused EGM96 asset. Passing tests only shows the spike's own paths survive, not that WorldWind as a whole does.
 */
val slim = providers.gradleProperty("spike.slim").map(String::toBoolean).getOrElse(false)

plugins {
    id("com.android.application")
}

android {
    namespace = "nz.bushline.spike.terrain"
    compileSdk = 37

    defaultConfig {
        applicationId = "nz.bushline.spike.terrain"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1-spike"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Shrunk release exists only to measure delivered bytes; it is signed with the debug key and never shipped.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (slim) proguardFiles("proguard-slim.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        // WorldWind's own Android examples enable desugaring for kotlinx-datetime on older API levels.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // WorldWind's Logger calls android.util.Log; JVM unit tests use the stub android.jar.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }

    if (slim) androidResources.ignoreAssetsPatterns += "EGM96.dat"
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("kotlin.time.ExperimentalTime")
    }
}

if (slim) {
    configurations.configureEach {
        exclude(group = "mil.nga.geopackage")
        exclude(group = "mil.nga", module = "sqlite-android")
        exclude(group = "com.j256.ormlite")
        exclude(group = "io.github.missioncommand")
    }
}

dependencies {
    implementation("earth.worldwind:worldwind:2.0.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
}
