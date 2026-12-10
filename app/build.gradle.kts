import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate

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
        versionCode = 18
        versionName = "0.4.2-core"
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

val generatedUpdateSignerResDir = layout.buildDirectory.dir("generated/update-signer-res")
val generatedUpdateSignerCertificate = generatedUpdateSignerResDir.map {
    it.file("raw/update_signer_cert.der")
}

/**
 * The update verifier trusts the same permanent certificate Android uses to
 * authenticate app updates. Only the public X.509 certificate is packaged;
 * the private keystore remains in the release environment.
 */
val generateUpdateSignerCertificate by tasks.registering {
    outputs.file(generatedUpdateSignerCertificate)
    // Always re-read the keystore and re-check the pinned fingerprint; do not
    // reuse a stale generated certificate if the signing material ever changes.
    outputs.upToDateWhen { false }
    doLast {
        val output = generatedUpdateSignerCertificate.get().asFile
        val keystorePath = providers.environmentVariable("SIGNING_KEYSTORE_PATH").orNull
        val storePassword = providers.environmentVariable("SIGNING_KEYSTORE_PASSWORD").orNull
        val keyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").orNull

        if (keystorePath.isNullOrBlank() || storePassword.isNullOrBlank() || keyAlias.isNullOrBlank()) {
            output.delete()
            logger.lifecycle("Permanent signing keystore unavailable; update signature verification remains fail-closed.")
            return@doLast
        }

        val keystoreFile = file(keystorePath)
        require(keystoreFile.isFile) { "PERMANENT_SIGNING_KEYSTORE_NOT_FOUND" }
        val certificate = sequenceOf("JKS", "PKCS12").firstNotNullOfOrNull { type ->
            runCatching {
                val keyStore = KeyStore.getInstance(type)
                keystoreFile.inputStream().use { keyStore.load(it, storePassword.toCharArray()) }
                keyStore.getCertificate(keyAlias) as? X509Certificate
            }.getOrNull()
        } ?: error("PERMANENT_SIGNING_CERTIFICATE_NOT_FOUND")

        val actualFingerprint = MessageDigest.getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val expectedFingerprint = "ee10dbf808f3362a5bc1a987a9c6c155a770c21e7bfcc53e2f482225c7ba8bcf"
        check(actualFingerprint == expectedFingerprint) {
            "UPDATE_SIGNER_CERTIFICATE_FINGERPRINT_MISMATCH"
        }

        output.parentFile.mkdirs()
        output.writeBytes(certificate.encoded)
    }
}

android.sourceSets.getByName("main").res.srcDir(generatedUpdateSignerResDir)
tasks.configureEach {
    val consumesAndroidResources =
        (name.startsWith("generate") && name.endsWith("Resources")) ||
        (name.startsWith("map") && name.endsWith("SourceSetPaths")) ||
        (name.startsWith("merge") && name.endsWith("Resources")) ||
        (name.startsWith("package") && name.endsWith("Resources")) ||
        (name.startsWith("process") && name.endsWith("Resources"))
    if (consumesAndroidResources) {
        dependsOn(generateUpdateSignerCertificate)
    }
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
