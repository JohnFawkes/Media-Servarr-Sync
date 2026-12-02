// AGP 9 compiles Kotlin itself (built-in Kotlin); putting the Kotlin Gradle
// plugin on the classpath pins the compiler to the catalog's Kotlin version.
buildscript {
    dependencies {
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.roborazzi) apply false
}
