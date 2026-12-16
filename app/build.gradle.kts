plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// PiMaps replaces the old PiMaps (CoMaps fork), installed as app.pimaps.dev: same package and same
// key, so it installs as an update and keeps the old data, permissions and Android Auto entry.
// The old app numbered its builds yyMMddCC (about 26 million): new builds start at 30 million.
val buildNumber = 17

android {
    namespace = "app.pimaps.next"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.pimaps.dev"
        minSdk = 26
        targetSdk = 35
        versionCode = 30_000_000 + buildNumber
        versionName = "0.15.0"
        buildConfigField("int", "BUILD_NUMBER", buildNumber.toString())
    }
    // The key of the old PiMaps exists only in the CI secrets. Without it the build keeps the default
    // debug signature and cannot update the installed app.
    val keystore = System.getenv("PIMAPS_KEYSTORE")
    signingConfigs {
        create("pimaps") {
            if (keystore != null) {
                storeFile = file(keystore)
                storeType = System.getenv("PIMAPS_KEYSTORE_TYPE") ?: "pkcs12"
                storePassword = System.getenv("PIMAPS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PIMAPS_KEY_ALIAS")
                keyPassword = System.getenv("PIMAPS_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (keystore != null) signingConfig = signingConfigs.getByName("pimaps")
        }
        // Distributed build. Without the key (local use) the release APK stays unsigned.
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystore != null) signingConfig = signingConfigs.getByName("pimaps")
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.car.app:app:1.4.0")
    implementation("androidx.car.app:app-projected:1.4.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("org.maplibre.gl:android-sdk:12.1.2")
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is only a stub in JVM tests.
    testImplementation("org.json:json:20240303")
}
