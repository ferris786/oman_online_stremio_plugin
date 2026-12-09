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
            // BOTH ABIs, and do not "optimise" this again without evidence.
            // v7.4.0 shipped arm64 only, reasoning that both TVs run
            // Android 14 so the 37MB armeabi-v7a half of libVLC was dead
            // weight. One of them answered "this app isn't compatible with
            // your TV": an Android 14 TV can still run a 32-bit userspace.
            // The launch log now records Build.SUPPORTED_ABIS; read it
            // before touching this line.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        minSdk = 21
        targetSdk = 34
        versionCode = 72
        versionName = "7.6.0"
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
