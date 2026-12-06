plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kmk.turkishtv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kmk.turkishtv"
        ndk {
            // arm64 only. libVLC's two ABIs were 78MB uncompressed of a 55MB
            // APK, and the 32-bit half is 37MB that neither TV can run -
            // both are Android 14 (SHIELD and MiTV-AFMU0). Halving the
            // download is the fix for updates that kept failing partway.
            // A 32-bit TV would answer "App not installed"; /apk/universal
            // still serves an every-CPU build for that case.
            abiFilters += listOf("arm64-v8a")
        }
        minSdk = 21
        targetSdk = 34
        versionCode = 70
        versionName = "7.4.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.6.0")
    implementation("org.videolan.android:libvlc-all:3.5.1")
}
