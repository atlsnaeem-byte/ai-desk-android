plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "pk.aidesk.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "pk.aidesk.app"
        minSdk = 26
        targetSdk = 35
        versionCode = maxOf(56, System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 56)
        versionName = "56"
    }

    // Release signing from CI secrets only (the app's existing key, so the APK installs over the installed app).
    val signingVariables = listOf(
        "AIDESK_KEYSTORE_PATH", "AIDESK_STORE_PASSWORD", "AIDESK_KEY_ALIAS", "AIDESK_KEY_PASSWORD"
    )
    val releaseSigningAvailable = signingVariables.all { !System.getenv(it).isNullOrBlank() }
    if (releaseSigningAvailable) {
        signingConfigs.create("production") {
            storeFile = rootProject.file(System.getenv("AIDESK_KEYSTORE_PATH"))
            storeType = "pkcs12"
            storePassword = System.getenv("AIDESK_STORE_PASSWORD")
            keyAlias = System.getenv("AIDESK_KEY_ALIAS")
            keyPassword = System.getenv("AIDESK_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseSigningAvailable) signingConfig = signingConfigs.getByName("production")
        }
        debug {
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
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
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
            "META-INF/INDEX.LIST")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Polymarket orders: keccak-256 + secp256k1 signatures (EIP-712)
    implementation("org.web3j:crypto:4.10.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
