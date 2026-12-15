plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.muhibkarim.samsungotg.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.muhibkarim.samsungotg.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 28
        versionName = "2.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val envPath = System.getenv("ANDROID_KEYSTORE_PATH").takeUnless { it.isNullOrBlank() }
            if (envPath != null) {
                storeFile = file(envPath)
                storeType = System.getenv("ANDROID_KEYSTORE_TYPE").takeUnless { it.isNullOrBlank() } ?: "PKCS12"
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD").takeUnless { it.isNullOrBlank() } ?: "samsung-otg-ci-temp"
                keyAlias = System.getenv("ANDROID_KEY_ALIAS").takeUnless { it.isNullOrBlank() } ?: "samsung-otg-release"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD").takeUnless { it.isNullOrBlank() } ?: "samsung-otg-ci-temp"
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (!System.getenv("ANDROID_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        buildConfig = true
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":loke-protocol"))
    implementation(project(":mode-switcher"))
    implementation(project(":os-catalog"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // Optional zero-root Shizuku integration for automatic USB-C Host + Power Source switching
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
