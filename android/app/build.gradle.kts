plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.runridehatch.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.runridehatch.app"
        minSdk = 26
        targetSdk = 36
        // Bei jedem Update beide Werte erhöhen
        versionCode = 3
        versionName = "1.5"
    }

    // Signatur-Schlüssel kommt nur beim automatischen Bau auf GitHub aus den Secrets
    // (ANDROID_KEYSTORE_BASE64 / ANDROID_KEYSTORE_PASSWORD) – er liegt nie im Repo.
    val ksPath = System.getenv("PP_KEYSTORE")
    signingConfigs {
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("PP_KEYSTORE_PASSWORD")
                keyAlias = "pedalpals"
                keyPassword = System.getenv("PP_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksPath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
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
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
}
