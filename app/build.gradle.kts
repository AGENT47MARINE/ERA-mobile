import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing lives outside the repo (SYSTEM-DESIGN.md §7.2): %USERPROFILE%\.era\signing.properties
// with storeFile, storePassword, keyAlias, keyPassword. Create it once with scripts\new-keystore.ps1.
val signingFile = File(System.getProperty("user.home"), ".era/signing.properties")
val signing = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }

android {
    namespace = "app.era.android"
    compileSdk = 36
    ndkVersion = "26.1.10909125"   // the same NDK as :models, so packaging strips debug symbols (73 MB -> 6 MB)

    defaultConfig {
        applicationId = "app.era.android"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-m1"
        ndk { abiFilters += "arm64-v8a" }          // PLAN.md §7.6: arm64 only
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"   // R7.4: scripts/test-emulator.ps1
    }

    signingConfigs {
        if (signingFile.exists()) {
            create("release") {
                storeFile = File(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"           // installs next to the release build, test data only
            versionNameSuffix = "-debug"
        }
        release {
            isDebuggable = false                     // adb run-as can't read the data of the daily build
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs { useLegacyPackaging = false }   // stored uncompressed and page-aligned in the APK
        resources { excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF") }   // BouncyCastle and jspecify both ship one
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/lockAssets"))
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// models.lock.json sits at the repo root (PLAN.md §14) and is bundled so the app can check pushed models
val copyModelLock by tasks.registering(Copy::class) {
    from(rootProject.file("models.lock.json"))
    into(layout.buildDirectory.dir("generated/lockAssets"))
}
tasks.named("preBuild") { dependsOn(copyModelLock) }

dependencies {
    implementation(project(":store"))
    implementation(project(":consent"))
    implementation(project(":models"))
    implementation(project(":wallet"))
    implementation(project(":trees"))
    implementation(project(":tasks"))
    implementation(project(":feed"))
    implementation(project(":brain"))

    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")   // the two home-screen widgets (PLAN.md §12)
    // Reading scans and photos on the phone: bundled OCR models (Devanagari also reads Latin), no download
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    // Camera scanning: crops and straightens pages; runs inside Google Play services, which fetches its module once
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // R7.4: tests on the emulator (Compose screens, SQLCipher, the backup crypto on ART); never in the release APK
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.06.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
