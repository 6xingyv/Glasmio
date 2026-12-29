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
fun File.isBellSourceRoot(): Boolean =
    resolve("shared/src").isDirectory &&
        resolve("desktop-app/src").isDirectory &&
        resolve("shared/src/commonMain/kotlin/com/mocharealm/bell").isDirectory

// A Gradle composite keeps the including settings' project root even when
// this checkout was chosen with Bell's -Pbell.glasmioDir and is not vendored.
val parentBell = gradle.parent?.rootProject?.takeIf { it.name == "Bell" }?.projectDir
val vendoredBell = glasmioRoot.parentFile.takeIf { it.name == "vendor" }?.parentFile
val explicitBell = providers.gradleProperty("glasmio.sfcompose.bellRoot").orNull?.let {
    file(it).also { candidate ->
        check(candidate.isBellSourceRoot()) { "Not a Bell source root: $candidate" }
    }
}
val bellRoot = sequenceOf(explicitBell, parentBell, vendoredBell)
    .filterNotNull()
    .firstOrNull { it.isBellSourceRoot() }
val bell = bellRoot != null
val appRoots = if (bellRoot != null) listOf(
    "shared/src/commonMain", "shared/src/jvmSharedMain", "shared/src/jvmMain", "desktop-app/src",
).map(bellRoot::resolve).filter { it.isDirectory }
else listOf(glasmioRoot.resolve("desktop-sample/src"))
val librarySources = rootProject.subprojects.filter { it.name.startsWith("glasmio-") }
    .flatMap { listOf("src/main", "src/desktopMain").map(glasmioRoot.resolve(it.name)::resolve) }
    .filter { it.isDirectory }
val sourceRoots = librarySources + appRoots
// Device appearances are a protocol type used by both platforms. Retain just this
// out-of-tree recipe file, rather than pulling the whole domain module into the scanner.
val appearanceSymbols = bellRoot?.resolve(
    "core/domain/src/commonMain/kotlin/com/mocharealm/bell/domain/model/DeviceAppearance.kt",
)?.takeIf(File::isFile)
val fontCatalog = glasmioRoot.resolve(
    "glasmio-icons/src/main/java/io/github/neoruaa/glasmio/icons/SfSymbolCatalog.kt",
)
val packager = glasmioRoot.resolve("scripts/package_sfcompose.py")
// A previous Windows output generation could have inherited a private tempfile ACL.
// Move the generated location once rather than changing permissions on that directory.
val generatedAssets = layout.buildDirectory.dir(
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        "generated/sfcompose-v2/resources"
    } else {
        "generated/sfcompose/resources"
    },
)
val pythonCommand = providers.gradleProperty("glasmio.sfcompose.python").orElse(
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3",
)
val packageSfComposeResources = tasks.register<Exec>("packageSfComposeResources") {
    inputs.files(public, fontCatalog, packager, glasmioRoot.resolve("scripts/generate_sf_symbol_catalog.py"))
    inputs.files(sourceRoots.map { fileTree(it) { include("**/*.kt", "**/*.xml") } })
    appearanceSymbols?.let { inputs.file(it) }
    if (bell) inputs.files(privateData)
    inputs.property("bellPrivateHome", bell)
    inputs.property("python", pythonCommand)
    outputs.dir(generatedAssets)
    doFirst {
        commandLine(
            listOf(
                pythonCommand.get(), packager.absolutePath, "--catalog", public.singleFile.absolutePath,
                "--font-catalog", fontCatalog.absolutePath, "--output", generatedAssets.get().asFile.absolutePath,
            ) + (sourceRoots + listOfNotNull(appearanceSymbols)).flatMap { listOf("--source", it.absolutePath) } +
                if (bell) listOf("--private-catalog", privateData.singleFile.absolutePath,
                    "--private-keep", "home", "--private-keep", "home.fill", "--private-keep", "automix") else emptyList(),
        )
    }
}
tasks.named<ProcessResources>("processResources") {
    dependsOn(packageSfComposeResources)
    from(generatedAssets)
}
