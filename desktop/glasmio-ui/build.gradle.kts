dependencies {
    api(project(":glasmio-glass"))
    implementation(project(":glasmio-window"))
    implementation("org.jetbrains.compose.ui:ui-backhandler:1.12.2")
    implementation("sh.calvin.reorderable:reorderable:3.1.0")
}
kotlin.sourceSets.getByName("test").kotlin.srcDir(rootDir.parentFile.resolve("glasmio-ui/src/test/java"))

// A separate Windows process with no Bell/account data or injected pointer events.
tasks.register<JavaExec>("windowsOwnedPresentationSmoke") {
    group = "verification"
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("io.github.neoruaa.glasmio.ui.WindowsOwnedPresentationSmokeKt")
    args(providers.gradleProperty("glasmio.windowsSmokeKind").orElse("menu").get())
}
