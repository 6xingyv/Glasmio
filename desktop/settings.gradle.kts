// Separate build: even configuration must not touch AGP, Android SDK or the AndroidX composite.
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { includeGroupByRegex("androidx\\..*") } }
        mavenCentral()
    }
}
// Resolve the same source publications when included by Bell or Clef.
val sourceDesktopSettings = settingsDir.resolve("../../../gradle/windows-desktop/source-build.settings.gradle")
if (sourceDesktopSettings.isFile) apply(from = sourceDesktopSettings)
rootProject.name = "GlasmioDesktop"
include("glasmio-core", "glasmio-icons", "glasmio-glass", "glasmio-ui",
    "glasmio-preference", "glasmio-scaffold", "glasmio-window", "desktop-sample")
