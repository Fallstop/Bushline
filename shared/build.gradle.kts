plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // iOS targets are deliberately absent: they need a macOS host to link and are not verified here.
    jvm()
    android {
        namespace = "nz.bushline.shared"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        withHostTest {}
    }
    jvmToolchain(21)

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The JVM tests read the real fixture manifest when it is present in the checkout.
tasks.withType<Test>().configureEach {
    systemProperty("bushline.repoRoot", rootProject.projectDir.absolutePath)
}
