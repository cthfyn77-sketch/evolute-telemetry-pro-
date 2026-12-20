plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingStoreFile = System.getenv("ANDROID_KEYSTORE_PATH")
    ?: throw GradleException("ANDROID_KEYSTORE_PATH is required for a stable Overlay signing identity")
val signingStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
    ?: throw GradleException("ANDROID_KEYSTORE_PASSWORD is required")
val signingKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
    ?: throw GradleException("ANDROID_KEY_PASSWORD is required")
val signingKeyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "evolute"

android {
    namespace = "ru.evolute.overlay"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.evolute.overlay"
        minSdk = 26
        targetSdk = 28
        versionCode = 4
        versionName = "0.1.3"
    }

    signingConfigs {
        create("persistent") {
            storeFile = file(signingStoreFile)
            storePassword = signingStorePassword
            keyAlias = signingKeyAlias
            keyPassword = signingKeyPassword
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("persistent")
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("persistent")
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
