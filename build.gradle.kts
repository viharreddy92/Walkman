// Top-level build file for the Walkman prototype.
// Offline cache holds Kotlin 2.3.x binaries only; AGP 9.5.3 asks for 2.4.0
// on the buildscript classpath, so align those two artifacts down.
buildscript {
    configurations.named("classpath") {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin" && requested.version == "2.4.0") {
                when (requested.name) {
                    "kotlin-stdlib" -> useVersion("2.3.20")
                    "kotlin-reflect" -> useVersion("2.3.21")
                }
                because("offline cache has no 2.4.0 binaries")
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}
