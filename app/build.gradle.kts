plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}
android {
    namespace = "com.evolute.telemetrypro"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.evolute.telemetrypro"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.4.1-core"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    val signingKeystorePath = providers.environmentVariable("SIGNING_KEYSTORE_PATH").orNull
    signingConfigs {
        create("release") {
            storeFile = if (signingKeystorePath.isNullOrBlank()) file("missing-release-keystore.jks") else file(signingKeystorePath)
            storePassword = providers.environmentVariable("SIGNING_KEYSTORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull
        }
    }
    buildTypes {
        getByName("debug") { if (!signingKeystorePath.isNullOrBlank()) signingConfig = signingConfigs.getByName("release") }
        getByName("release") { signingConfig = signingConfigs.getByName("release"); isMinifyEnabled = false }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython("python3.12")
        pip { install("httpx==0.28.1") }
    }
}
dependencies {
    implementation(project(":core-contracts"))
    implementation(project(":core-runtime"))
    implementation(project(":core-operations"))
    implementation(project(":core-security"))
    implementation(project(":core-configuration"))
    implementation(project(":core-compatibility"))
    implementation(project(":core-data"))
    implementation(project(":core-collection"))
    implementation(project(":core-analytics"))
    implementation(project(":core-trips-charging"))
    implementation(project(":core-presentation"))
    implementation(project(":core-observability"))
    implementation(project(":core-diagnostics"))
    implementation(project(":core-update"))
    implementation(project(":core-architecture"))
    implementation(project(":android-adapters"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.03.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
