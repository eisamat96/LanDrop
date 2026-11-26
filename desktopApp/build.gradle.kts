import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    compilerOptions {
        optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }
}

dependencies {
    implementation(project(":ui"))
    implementation(compose.desktop.currentOs)
    implementation(libs.coroutines.swing)
    implementation(libs.kermit)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.body.limit)
    implementation(platform(libs.netty.bom)) // newer than the one Ktor brings
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.tls.certificates)
    implementation(libs.jmdns)
    runtimeOnly(libs.slf4j.nop) // silences "No SLF4J providers" from Netty/dbus-java
    implementation(libs.zxing.core)
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport)

    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.sqlite.bundled) // builds a version 1 database for the migration test
    testImplementation(libs.ktor.server.test.host)
}

// jpackage isn't in every JDK (the Android Studio JBR lacks it), so packaging uses a provisioned Temurin
val packagingJdk = javaToolchains.launcherFor {
    languageVersion = JavaLanguageVersion.of(25)
    vendor = JvmVendorSpec.ADOPTIUM
}

compose.desktop {
    application {
        mainClass = "dev.emili.landrop.MainKt"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")
        javaHome = packagingJdk.get().metadata.installationPath.asFile.absolutePath
        buildTypes.release.proguard { isEnabled = false }

        nativeDistributions {
            targetFormats(TargetFormat.Rpm)
            packageName = "landrop"
            packageVersion = "0.7.1"
            description = "Send text and files between phone and desktop over the local network"
            vendor = "Emili"
            // suggestRuntimeModules output (jdk.security.auth: D-Bus SASL), plus java.naming/java.sql loaded reflectively
            modules("java.instrument", "java.management", "jdk.jfr", "jdk.security.auth", "jdk.unsupported", "java.naming", "java.sql")
            linux {
                iconFile = layout.projectDirectory.file("icons/icon.png")
                rpmLicenseType = "MIT"
                appCategory = "Network"
                shortcut = true
            }
        }
    }
}
