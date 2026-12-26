plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.local.statusmark"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.local.statusmark"
        minSdk = 26
        targetSdk = 33
        versionCode = 5
        versionName = "1.0.4"
    }

    signingConfigs {
        create("release") {
            storeFile = file("release.p12")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "wubiao2026"
            keyAlias = System.getenv("KEY_ALIAS") ?: "wubiao"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "wubiao2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
