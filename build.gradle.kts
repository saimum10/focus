// Top-level build file. Plugins are declared here (not applied) so every module
// resolves the same versions from gradle/libs.versions.toml.
//
// AGP 9 has built-in Kotlin: do NOT add org.jetbrains.kotlin.android.
// AGP 9.0-9.5 bring Kotlin Gradle plugin 2.2.10 with them. The buildscript classpath below is the
// documented way to use a newer one; it must stay equal to the Compose compiler plugin version.
// Versions that belong together (see README, "Versions"): AGP, Gradle (wrapper), Kotlin, KSP, compileSdk.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
