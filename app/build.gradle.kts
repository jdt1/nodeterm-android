plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "dev.nodeterm.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.nodeterm.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    // Release signing: keystore lives OUTSIDE the repo (~/.android/nodeterm-release.jks).
    // Override via env: NODETERM_KEYSTORE / NODETERM_KEYSTORE_PASS / NODETERM_KEY_ALIAS.
    val ksPath = System.getenv("NODETERM_KEYSTORE")
        ?: (System.getProperty("user.home") + "/.android/nodeterm-release.jks")
    val ksFile = file(ksPath)
    if (ksFile.exists()) {
        signingConfigs {
            create("release") {
                storeFile = ksFile
                storePassword = System.getenv("NODETERM_KEYSTORE_PASS") ?: "nodeterm-release"
                keyAlias = System.getenv("NODETERM_KEY_ALIAS") ?: "nodeterm"
                keyPassword = System.getenv("NODETERM_KEYSTORE_PASS") ?: "nodeterm-release"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (ksFile.exists()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // QR pairing scan
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // NaCl (crypto_box / Ed25519) — same primitives as the desktop's tweetnacl
    implementation("com.goterl:lazysodium-android:5.1.0@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
