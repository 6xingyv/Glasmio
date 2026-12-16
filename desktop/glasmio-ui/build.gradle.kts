dependencies {
    api(project(":glasmio-glass"))
    implementation("org.jetbrains.compose.ui:ui-backhandler:1.12.2")
    implementation("sh.calvin.reorderable:reorderable:3.1.0")
}
kotlin.sourceSets.getByName("test").kotlin.srcDir(rootDir.parentFile.resolve("glasmio-ui/src/test/java"))
