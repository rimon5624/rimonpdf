plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionName = "1.5.1"

android {
    namespace = "com.rimon.pdf"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rimon.pdf"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = project.findProperty("ver") as String? ?: appVersionName      // -Pver: tests of the update check
        // one APK for all ARM phones and tablets, 64-bit and 32-bit; the emulator tests build the same thing with -Pabi=x86_64
        ndk { abiFilters += (project.findProperty("abi") as String? ?: "arm64-v8a,armeabi-v7a").split(",") }
    }

    androidResources {
        generateLocaleConfig = false
        noCompress += "traineddata"
    }

    // Fixed signing key from GitHub Secrets, so every update installs over the previous version.
    val ksFile = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (ksFile != null) create("fixed") {
            storeFile = file(ksFile)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (ksFile != null) signingConfigs.getByName("fixed") else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
            if (ksFile != null) signingConfig = signingConfigs.getByName("fixed")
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
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
            "org/bouncycastle/pqc/**", "org/bouncycastle/x509/*.properties")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Free PDF engine: Android PdfRenderer (PDFium) for display + PdfBox-Android (Apache 2.0) for editing
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Free on-device document scanner (Google Play services)
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")
    // Free barcode / QR reading (Google Play services)
    implementation("com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1")
    // Free offline OCR (Tesseract, Apache 2.0) — Hebrew + English
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    // Fingerprint / face / PIN lock
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    // Own document camera (free)
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
}
