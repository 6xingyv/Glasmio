dependencies {
    api("io.github.kyant0:shapes:1.2.1")
}

// Re-run the upstream typography suite against the real Desktop Material runtime.
kotlin.sourceSets.getByName("test").kotlin.srcDir(rootDir.parentFile.resolve("glasmio-core/src/test/java"))
