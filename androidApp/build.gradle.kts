import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Wake ping: the Firebase app's ids, kept out of git. Missing = the app builds without push.
val fcm = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

android {
    namespace = "dev.emili.landrop"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.emili.landrop"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.compileSdk.get().toInt()
        versionCode = 11
        versionName = "0.8.0"
        // Real phone (arm64) + emulator (x86_64); the native SQLite lib is per ABI
        mapOf("FCM_APP_ID" to "fcm.appId", "FCM_API_KEY" to "fcm.apiKey", "FCM_PROJECT_ID" to "fcm.projectId", "FCM_SENDER_ID" to "fcm.senderId")
            .forEach { (field, key) -> buildConfigField("String", field, "\"${fcm.getProperty(key).orEmpty()}\"") }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal sideload: release build (R8 + resource shrinking) signed with the debug key
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    packaging {
        resources.excludes += listOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/DEPENDENCIES")
    }
}

kotlin {
    compilerOptions {
        optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }
}

dependencies {
    implementation(project(":ui"))
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.work.runtime)
    implementation(libs.code.scanner)
    implementation(libs.firebase.messaging) // wake ping only: no Analytics, no google-services plugin
}
