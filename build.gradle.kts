buildscript {
    dependencies {
        // AGP 9 compiles Kotlin itself but bundles an older compiler. This pins the one the
        // Compose compiler plugin below was built for.
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose.compiler) apply false
}
