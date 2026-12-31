pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "HyprTrack"
include(":app")

// Keep the CI instrumentation APK out of normal builds and Android Studio.
if (providers.gradleProperty("withUpgradeProbe").isPresent) {
    include(":upgrade")
    project(":upgrade").projectDir = file("ci/upgrade")
}
