plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.terrasync.vtmbench"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.terrasync.vtmbench"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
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
    kotlinOptions { jvmTarget = "17" }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.mapsforge:vtm:0.25.0")
    implementation("org.mapsforge:vtm-android:0.25.0")
    implementation("org.mapsforge:vtm-android:0.25.0:natives-arm64-v8a")
    implementation("org.mapsforge:vtm-http:0.25.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.slf4j:slf4j-android:1.7.36")
}
