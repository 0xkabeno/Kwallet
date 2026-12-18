plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version comes from the web app: const APP_VERSION = 'x.y'
val appVersion: String = Regex("const APP_VERSION = '([0-9.]+)'")
    .find(rootProject.file("web/index.html").readText())?.groupValues?.get(1) ?: "1.0"
val parts = appVersion.split(".").map { it.toIntOrNull() ?: 0 }
val code = (parts.getOrElse(0) { 1 }) * 10000 + (parts.getOrElse(1) { 0 }) * 100 + (parts.getOrElse(2) { 0 })

android {
    namespace = "app.kwallet"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.kwallet"
        minSdk = 24
        targetSdk = 34
        versionCode = code
        versionName = appVersion
        // v3.97 P0: true only in the CI emulator job (-PkwE2E=true): lets the device check drive the WebViews over DevTools
        buildConfigField("boolean", "E2E", if (project.findProperty("kwE2E") == "true") "true" else "false")
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KW_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storeType = if (ks.endsWith(".p12")) "pkcs12" else "jks"
                storePassword = System.getenv("KW_STORE_PASSWORD")
                keyAlias = System.getenv("KW_KEY_ALIAS")
                keyPassword = System.getenv("KW_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val rel = signingConfigs.getByName("release")
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
        }
    }

    sourceSets {
        getByName("main") { assets.srcDirs("src/main/assets") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging { resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.biometric:biometric:1.1.0")
    // v3.99.52: 0-byte passkeys (beta), Kwallet's own Credential Manager provider (API 34+). Pure on-device, no network
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    // v3.99.14: QR air-gap scanner (CameraX + ZXing core, bundled, pure on-device; no Play services, no network)
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.zxing:core:3.5.3")
    // Headless JS runtime (no WebView) exclusively for the Monero wallet2 WASM offline tx signer (assets/xmr/hwxmr.js)
    implementation("androidx.javascriptengine:javascriptengine:1.0.0-beta01")
    // v3.99.50: TextAuth engine signatures (Ed25519 for the vault ICP identity, secp256k1 for BIP-340 Nostr), pure Java, offline
    // v3.99.51: 1.80 for ML-KEM-768 (FIPS 203), the post-quantum half of the engine slot wrap
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    // v3.99.50: JVM & Robolectric unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
}
