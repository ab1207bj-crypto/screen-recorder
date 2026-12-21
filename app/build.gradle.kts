plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GANTI dengan link produk Premium Anda di Lynk
val premiumUrl = "https://lynk.id/GANTI-LINK-PREMIUM-ANDA"

android {
    namespace = "id.abipraya.ardrecorder"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.abipraya.ardrecorder"   // dasar; edisi Gratis menambah akhiran ".free"
        minSdk = 29          // Android 10+
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // Kunci debug tetap (ikut di repo) supaya SHA-1 selalu sama di Android Studio
    // dan GitHub Actions. Dibutuhkan untuk login Google Drive (OAuth).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // Kunci rilis (opsional): diisi lewat variabel lingkungan / GitHub Secrets. Tanpa itu, rilis ditandatangani kunci debug.
    val releaseKeystore: String? = System.getenv("RELEASE_KEYSTORE")
    if (releaseKeystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseKeystore != null) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }

    // Dua edisi: Gratis dan Premium (dapat dipasang bersamaan karena applicationId berbeda)
    flavorDimensions += "edition"
    productFlavors {
        create("free") {
            dimension = "edition"
            applicationIdSuffix = ".free"
            versionNameSuffix = "-free"
            buildConfigField("boolean", "PREMIUM", "false")
            buildConfigField("String", "PREMIUM_URL", "\"$premiumUrl\"")
            resValue("string", "app_name", "ARD Recorder")
        }
        create("premium") {
            dimension = "edition"
            versionNameSuffix = "-premium"
            buildConfigField("boolean", "PREMIUM", "true")
            buildConfigField("String", "PREMIUM_URL", "\"$premiumUrl\"")
            resValue("string", "app_name", "ARD Recorder Premium")
        }
    }
    lint { checkReleaseBuilds = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    // Pindai dokumen (modul pemindai diunduh oleh Google Play Services) dan OCR teks
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // QR code identitas pada hasil pindaian
    implementation("com.google.zxing:core:3.5.3")
    // Perkecil video (transcode H.264)
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")
}
