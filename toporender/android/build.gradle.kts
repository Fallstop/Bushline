plugins {
    id("com.android.application") version "9.3.1"
}

android {
    namespace = "nz.bushline.toporender"
    compileSdk = 37
    defaultConfig {
        applicationId = "nz.bushline.toporender"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }
    // The pack is already compressed; storing it lets the asset be read in place.
    androidResources { noCompress += "tpk" }
}
