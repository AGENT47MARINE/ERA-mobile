import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// M0 is a throwaway benchmark (PLAN.md §15). It is built as a debuggable debug build on purpose so
// results can also be read with `adb shell run-as app.era.m0` — it stores counts and timings, plus
// only the OCR text of screenshots you push to it yourself.
android {
    namespace = "app.era.m0"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.era.m0"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-m0"
        // The phone has little free space: ship only the 64-bit ARM libraries (the plan is arm64-only anyway)
        ndk { abiFilters += "arm64-v8a" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
}
