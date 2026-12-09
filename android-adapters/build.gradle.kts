plugins { id("com.android.library"); id("org.jetbrains.kotlin.android") }
android {
 namespace = "com.evolute.core.android"
 compileSdk = 35
 defaultConfig { minSdk = 26 }
 compileOptions {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
 }
 kotlinOptions { jvmTarget = "17" }
}
dependencies {
 api(project(":core-contracts"))
 implementation(project(":core-runtime"))
 implementation(project(":core-security"))
}
