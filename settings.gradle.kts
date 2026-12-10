pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.chaquo.python") {
                useModule("com.chaquo.python:gradle:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "EvoluteTelemetryPro"
include(":app", ":core-contracts", ":core-runtime", ":core-operations", ":core-security", ":core-configuration", ":core-compatibility", ":core-data", ":core-collection", ":core-analytics", ":core-trips-charging", ":core-presentation", ":core-observability", ":core-diagnostics", ":core-update", ":core-architecture", ":android-adapters")
