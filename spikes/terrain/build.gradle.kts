// Versions mirror WorldWind Kotlin v2.0.6's own tagged build (AGP 9.2.1, Kotlin 2.4.0, compileSdk 37).
plugins {
    id("com.android.application") version "9.2.1" apply false
    // AGP 9 compiles Kotlin itself; this only pins the Kotlin compiler able to read WorldWind's 2.4 metadata.
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
}
