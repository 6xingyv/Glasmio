dependencies {
    api(project(":glasmio-ui"))
    api("androidx.navigation3:navigation3-runtime:1.2.0")
    api("org.jetbrains.androidx.navigation3:navigation3-ui:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.compose.ui:ui-backhandler:1.12.2")
    api("androidx.navigationevent:navigationevent-compose:1.1.2")
    implementation("androidx.collection:collection:1.5.0")
}
kotlin.sourceSets.getByName("test").kotlin.srcDir(rootDir.parentFile.resolve("glasmio-scaffold/src/test/java"))
