plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Номерът на версията идва от GitHub Actions (-PbuildNumber=N). Локално е 1.
// Към него се добавя 10, за да е по-голям от досегашния versionCode 2.
val buildNumber = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
val keystore: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "bg.solar.nightcharge"
    compileSdk = 36

    defaultConfig {
        applicationId = "bg.solar.nightcharge"
        minSdk = 26
        targetSdk = 36
        versionCode = 10 + buildNumber
        versionName = "1.2.$buildNumber"
    }

    signingConfigs {
        create("release") {
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")?.ifBlank { null } ?: "besolar"
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            // R8: смалява и оптимизира кода (Google Play го изисква при DEX над 10 MB).
            // mapping.txt влиза в AAB-то, така че Play Console показва четими сривове.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Без ключа от GitHub секретите се подписва с debug ключ (само за локални проби).
            signingConfig = if (keystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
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
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}
