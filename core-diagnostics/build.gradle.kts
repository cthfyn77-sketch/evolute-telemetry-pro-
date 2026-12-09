plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17) }
dependencies { api(project(":core-contracts")); implementation(project(":core-runtime")); implementation(project(":core-collection")); implementation(project(":core-analytics")); testImplementation("junit:junit:4.13.2") }
