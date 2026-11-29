pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Glasmio"

val composeSource = file("../androidx")
if (composeSource.resolve("settings.gradle").isFile) {
    includeBuild(composeSource) {
        dependencySubstitution {
            listOf("ui", "ui-graphics").forEach { artifact ->
                substitute(module("androidx.compose.ui:$artifact")).using(project(":compose:ui:$artifact"))
                substitute(module("androidx.compose.ui:$artifact-android")).using(project(":compose:ui:$artifact"))
            }
        }
    }
}
include(":glasmio-core", ":glasmio-glass", ":glasmio-ui", ":glasmio-scaffold", ":glasmio-preference", ":glasmio-icons", ":sample")
