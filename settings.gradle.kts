rootProject.name = "LanDrop"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Provisions the full JDK (with jpackage) used for packaging, see desktopApp/build.gradle.kts
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":core", ":ui", ":desktopApp", ":androidApp")
