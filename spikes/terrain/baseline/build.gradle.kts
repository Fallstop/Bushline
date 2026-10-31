// Empty app with the spike's exact toolchain and shrink settings: the denominator for incremental APK bytes.
plugins {
    id("com.android.application")
}

android {
    namespace = "nz.bushline.spike.baseline"
    compileSdk = 37
    defaultConfig {
        applicationId = "nz.bushline.spike.baseline"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1-baseline"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
