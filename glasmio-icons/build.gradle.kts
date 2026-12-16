import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}
android { namespace = "io.github.neoruaa.glasmio.icons" }

val sfComposeVersion = "0.1.2"
val symbolData = configurations.create("symbolData") {
    isCanBeConsumed = false
    isTransitive = false
}
val privateSymbolData = configurations.create("privateSymbolData") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    add(privateSymbolData.name, "io.github.nevodev:sfcompose-catalog-private:$sfComposeVersion:build-data@zip")
    api(platform("androidx.compose:compose-bom:2026.09.00"))
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation:1.12.1")
    api("androidx.compose.material3:material3:1.4.0")
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.github.nevodev:sfcompose") {
        // The packed schema and ink measurements use this renderer's versioned format.
        version { strictly("[$sfComposeVersion]") }
        // Keep the Compose versions selected by Glasmio and its host.
        exclude(group = "androidx.compose", module = "compose-bom")
    }
    add(symbolData.name, "io.github.nevodev:sfcompose-catalog:$sfComposeVersion:build-data@zip")
}

@CacheableTask
abstract class PackageSfComposeAssets @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:Input abstract val python: Property<String>
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val packager: RegularFileProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val catalog: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val fontCatalog: RegularFileProperty
    @get:Internal abstract val sourceRoots: ConfigurableFileCollection
    @get:Input val selected: Boolean get() = !sourceRoots.isEmpty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    val sources get() = sourceRoots.asFileTree.matching { include("**/*.kt", "**/*.java", "**/*.xml") }
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val privateCatalog: ConfigurableFileCollection
    @get:Input abstract val privateKeep: ListProperty<String>
    @get:Input abstract val keep: ListProperty<String>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val args = listOf(
            python.get(), packager.get().asFile.absolutePath,
            "--catalog", catalog.singleFile.absolutePath,
            "--font-catalog", fontCatalog.get().asFile.absolutePath,
            "--output", outputDirectory.get().asFile.absolutePath,
        ) + sourceRoots.files.flatMap { listOf("--source", it.absolutePath) } +
            keep.get().flatMap { listOf("--keep", it) } +
            if (privateKeep.get().isEmpty()) emptyList() else
                listOf("--private-catalog", privateCatalog.singleFile.absolutePath) +
                    privateKeep.get().flatMap { listOf("--private-keep", it) }
        execOperations.exec { commandLine(args) }
    }
}

val hostBuild = gradle.parent?.rootProject ?: rootProject
// A vendored Bell APK must not bundle the entire symbol catalog. An explicit
// sourceRoots still wins (the empty string requests the complete catalog).
val bellSources = if (hostBuild.name == "Bell" && hostBuild.file("vendor/Glasmio/glasmio-icons") == projectDir) {
    listOf("shared/src", "android-app/src", "core/domain/src", "core/data/src", "core/playback/src")
        .map(hostBuild::file).filter { it.isDirectory }
} else emptyList()
val hostSources = hostBuild.providers.gradleProperty("glasmio.sfcompose.sourceRoots").orNull
    ?.split(File.pathSeparator)?.filter(String::isNotBlank)?.map(hostBuild::file) ?: bellSources
val retainedSymbols = hostBuild.providers.gradleProperty("glasmio.sfcompose.keep").orNull
    ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
val componentSources = rootProject.subprojects.filter { it.name.startsWith("glasmio-") }
    .map { it.file("src/main") }

// Bell includes the modules as direct subprojects, not a composite build.
val glasmioRoot = layout.projectDirectory.dir("..")
val sfPython = providers.gradleProperty("glasmio.sfcompose.python").orElse(
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
)

fun registerSymbolAssets(name: String, selectedRoots: List<File>) =
    tasks.register<PackageSfComposeAssets>("package${name}SfComposeAssets") {
        python.set(sfPython)
        packager.set(glasmioRoot.file("scripts/package_sfcompose.py"))
        fontCatalog.set(layout.projectDirectory.file("src/main/java/io/github/neoruaa/glasmio/icons/SfSymbolCatalog.kt"))
        inputs.file(glasmioRoot.file("scripts/generate_sf_symbol_catalog.py")).withPathSensitivity(PathSensitivity.NONE)
        catalog.from(symbolData)
        if (selectedRoots.isNotEmpty()) {
            sourceRoots.from(componentSources, selectedRoots)
        }
        keep.set(retainedSymbols)
        // Bell uses just the private Home and Home.Fill geometry, never the private AAR.
        if (bellSources.isNotEmpty()) {
            privateCatalog.from(privateSymbolData)
            privateKeep.set(listOf("home", "home.fill"))
        } else privateKeep.set(emptyList())
        outputDirectory.set(layout.buildDirectory.dir("generated/sfcompose/$name/assets"))
    }

val librarySymbols = registerSymbolAssets("Library", hostSources)
val demoSymbols = registerSymbolAssets("Demo", listOf(glasmioRoot.dir("sample/src/main").asFile))
androidComponents.onVariants { variant ->
    val symbols = if (variant.buildType == "demo") demoSymbols else librarySymbols
    variant.sources.assets?.addGeneratedSourceDirectory(symbols, PackageSfComposeAssets::outputDirectory)
}
