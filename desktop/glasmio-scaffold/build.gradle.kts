dependencies {
    api(project(":glasmio-ui"))
    api("androidx.navigation3:navigation3-runtime:1.2.0")
    // Glasmio exposes Miuix NavDisplayTransitionEffects; stock Navigation3 UI
    // has overlapping packages but lacks this type and uses a different back-handler ABI.
    api("top.yukonga.miuix.kmp:miuix-navigation3-ui:0.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    api("androidx.navigationevent:navigationevent-compose:1.1.2")
    implementation("androidx.collection:collection:1.5.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
kotlin.sourceSets.getByName("test").kotlin.srcDir(rootDir.parentFile.resolve("glasmio-scaffold/src/test/java"))
