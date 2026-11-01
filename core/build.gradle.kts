plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    jvm("desktop")
    android {
        namespace = "dev.emili.landrop.core"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.serialization.json)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
            api(libs.room.runtime)
            api(libs.kermit)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        // JVM code shared by desktop and Android: TLS pinning (javax.net.ssl), OkHttp, java.io streams
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                api(libs.ktor.client.okhttp)
            }
        }
        // Desktop bundles SQLite; Android uses the platform's (saves ~2.4 MB of native libs in the APK)
        val desktopMain by getting {
            dependsOn(jvmCommonMain)
            dependencies { implementation(libs.sqlite.bundled) }
        }
        androidMain.get().dependsOn(jvmCommonMain)
        androidMain.dependencies { implementation(libs.sqlite.framework) }
    }
}

dependencies {
    add("kspDesktop", libs.room.compiler)
    add("kspAndroid", libs.room.compiler)
}

room3 {
    schemaDirectory("$projectDir/schemas")
}
