// Android uses the SFCompose AAR. Desktop draws the same packed static catalog with Skia.
kotlin.sourceSets.getByName("main").kotlin.exclude("**/GlasmioSfComposeAssets.kt", "**/SfComposeIcon.kt")
dependencies {
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
}

dependencies {
    implementation("org.json:json:20250517")
    implementation("androidx.collection:collection:1.5.0")
}

val public = configurations.create("sfComposePublic") {
    isTransitive = false
    isCanBeConsumed = false
}
val privateData = configurations.create("sfComposePrivate") {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies {
    add(public.name, "io.github.nevodev:sfcompose-catalog:0.1.2:build-data@zip")
    add(privateData.name, "io.github.nevodev:sfcompose-catalog-private:0.1.2:build-data@zip")
}
val glasmioRoot = rootDir.parentFile
val candidateHost = glasmioRoot.parentFile.parentFile
val bell = glasmioRoot.parentFile.name == "vendor" &&
    candidateHost.resolve("shared/src").isDirectory && candidateHost.resolve("desktop-app/src").isDirectory
val appRoots = if (bell) listOf(
    "shared/src/commonMain", "shared/src/jvmSharedMain", "shared/src/jvmMain", "desktop-app/src",
).map(candidateHost::resolve).filter { it.isDirectory }
else listOf(glasmioRoot.resolve("desktop-sample/src"))
val librarySources = rootProject.subprojects.filter { it.name.startsWith("glasmio-") }
    .flatMap { listOf("src/main", "src/desktopMain").map(glasmioRoot.resolve(it.name)::resolve) }
    .filter { it.isDirectory }
val sourceRoots = librarySources + appRoots
val fontCatalog = glasmioRoot.resolve(
    "glasmio-icons/src/main/java/io/github/neoruaa/glasmio/icons/SfSymbolCatalog.kt",
)
val packager = glasmioRoot.resolve("scripts/package_sfcompose.py")
val generatedAssets = layout.buildDirectory.dir("generated/sfcompose/resources")
val pythonCommand = providers.gradleProperty("glasmio.sfcompose.python").orElse(
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3",
)
val packageSfComposeResources = tasks.register<Exec>("packageSfComposeResources") {
    inputs.files(public, fontCatalog, packager, glasmioRoot.resolve("scripts/generate_sf_symbol_catalog.py"))
    inputs.files(sourceRoots.map { fileTree(it) { include("**/*.kt", "**/*.xml") } })
    if (bell) inputs.files(privateData)
    inputs.property("bellPrivateHome", bell)
    inputs.property("python", pythonCommand)
    outputs.dir(generatedAssets)
    doFirst {
        commandLine(
            listOf(
                pythonCommand.get(), packager.absolutePath, "--catalog", public.singleFile.absolutePath,
                "--font-catalog", fontCatalog.absolutePath, "--output", generatedAssets.get().asFile.absolutePath,
            ) + sourceRoots.flatMap { listOf("--source", it.absolutePath) } +
                if (bell) listOf("--private-catalog", privateData.singleFile.absolutePath,
                    "--private-keep", "home", "--private-keep", "home.fill") else emptyList(),
        )
    }
}
tasks.named<ProcessResources>("processResources") {
    dependsOn(packageSfComposeResources)
    from(generatedAssets)
}
