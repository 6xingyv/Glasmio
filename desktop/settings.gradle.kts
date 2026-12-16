// Separate build: even configuration must not touch AGP, Android SDK or the AndroidX composite.
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { includeGroupByRegex("androidx\\..*") } }
        mavenCentral()
    }
}
rootProject.name = "GlasmioDesktop"
include("glasmio-core", "glasmio-icons", "glasmio-glass", "glasmio-ui",
    "glasmio-preference", "glasmio-scaffold", "desktop-sample")
