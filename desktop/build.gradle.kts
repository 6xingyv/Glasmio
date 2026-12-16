import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

val platform = when {
    System.getProperty("os.name").startsWith("Windows") -> "windows"
    System.getProperty("os.name").startsWith("Mac") -> "macos"
    System.getProperty("os.name").startsWith("Linux") -> "linux"
    else -> error("Unsupported Compose Desktop OS: ${System.getProperty("os.name")}")
}
val arch = when (System.getProperty("os.arch")) {
    "aarch64", "arm64" -> "arm64"
    "amd64", "x86_64" -> "x64"
    else -> error("Unsupported Compose Desktop architecture: ${System.getProperty("os.arch")}")
}
val composeVersion = "1.12.2"
val desktopRuntime = "org.jetbrains.compose.desktop:desktop-jvm-$platform-$arch:$composeVersion"
val sourceRoot = rootDir.parentFile
val release = java.util.Properties().apply {
    sourceRoot.resolve("gradle.properties").inputStream().use { load(it) }
}

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jetbrains.kotlin.plugin.compose")
    group = release.getProperty("GROUP")
    version = release.getProperty("VERSION_NAME")
    val src = sourceRoot.resolve(name).resolve("src")
    val sample = name == "desktop-sample"
    configure<KotlinJvmProjectExtension> {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        sourceSets.getByName("main").kotlin.apply {
            if (sample) srcDir(src.resolve("main/kotlin")) else {
                // Desktop adapters shadow the same relative path only. All other files
                // come straight from upstream; no generated rewrites or Android stubs.
                val overrides = src.resolve("desktopMain/kotlin")
                setSrcDirs(listOf(src.resolve("main/java"), src.resolve("main/kotlin"), overrides))
                exclude {
                    !it.isDirectory && !it.file.startsWith(overrides) &&
                        overrides.resolve(it.relativePath.pathString).isFile
                }
            }
        }
        sourceSets.getByName("test").kotlin.srcDir(src.resolve("desktopTest/kotlin"))
    }
    configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        sourceSets.getByName("main").resources.apply {
            srcDir(src.resolve(if (sample) "main/resources" else "desktopMain/resources"))
            if (project.name in listOf("glasmio-ui", "glasmio-icons"))
                srcDir(src.resolve("main/res/drawable-nodpi"))
        }
        sourceSets.getByName("test").resources.srcDir(src.resolve("desktopTest/resources"))
    }
    val module = name
    tasks.named<ProcessResources>("processResources") {
        from(sourceRoot) {
            include("LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/Apache-2.0.txt")
            into("META-INF/glasmio/$module")
        }
    }
    dependencies {
        add("api", "org.jetbrains.compose.ui:ui:$composeVersion")
        add("api", "org.jetbrains.compose.foundation:foundation:$composeVersion")
        add("api", "org.jetbrains.compose.material3:material3:1.12.0-alpha03")
        add("api", "org.jetbrains.compose.runtime:runtime:$composeVersion")
        add("implementation", "androidx.annotation:annotation:1.9.1")
        add("implementation", "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        add("runtimeOnly", "org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
        add("testImplementation", "org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
        add("testRuntimeOnly", desktopRuntime)
        if (sample) add("implementation", desktopRuntime)
    }
    tasks.withType<Test>().configureEach { useJUnit() }
}
