dependencies {
    api(project(":glasmio-glass"))
    implementation("net.java.dev.jna:jna:5.18.1")
}

val macHost = System.getProperty("os.name").startsWith("Mac")
val macEnabled = providers.gradleProperty("glasmio.macos.native").orElse("auto")
val macInputs = rootDir.parentFile.resolve("glasmio-window/src/desktopMain/native/macos")
val macOutput = layout.buildDirectory.dir("generated/glasmio-window-macos")
if (macHost) {
    val buildMacWindowMaterial = tasks.register<Exec>("buildMacWindowMaterial") {
        val arch = System.getProperty("os.arch")
        inputs.dir(macInputs)
        inputs.property("arch", arch)
        outputs.dir(macOutput)
        onlyIf {
            when (macEnabled.get()) {
                "true" -> true
                "false" -> false
                else -> ProcessBuilder("/usr/bin/xcrun", "--find", "clang")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
            }
        }
        environment("JAVA_HOME", System.getProperty("java.home"))
        environment("GLASMIO_MACOS_ARCH", arch)
        commandLine("/bin/sh", macInputs.resolve("build.sh"), macOutput.get().asFile)
    }
    if (macEnabled.get() != "false") tasks.named<ProcessResources>("processResources") {
        dependsOn(buildMacWindowMaterial)
        from(macOutput)
    }
}

// The bridge is optional; stock Windows materials still require no native build.
// An app can package a verified prebuilt DLL without installing a C++ SDK.
val hostAcrylic = providers.gradleProperty("glasmio.windows.hostAcrylicDll")
    .orElse(providers.environmentVariable("GLASMIO_WINDOWS_HOST_ACRYLIC_DLL"))
if (hostAcrylic.isPresent) {
    val dll = file(hostAcrylic.get())
    require(dll.isFile && dll.extension.equals("dll", ignoreCase = true)) {
        "glasmio.windows.hostAcrylicDll must point to the x64 glasmio-host-acrylic.dll"
    }
    tasks.named<ProcessResources>("processResources") {
        from(dll) {
            into("glasmio-window/windows/x64")
            rename { "glasmio-host-acrylic.dll" }
        }
    }
}

// Package the source-built share bridge for app distributions. The caption
// opt-in can still use its separate explicit path and optional SDK bootstrap.
val windowsShare = providers.gradleProperty("glasmio.windows.shareDll")
if (windowsShare.isPresent) {
    val dll = file(windowsShare.get())
    require(dll.isFile && dll.extension.equals("dll", ignoreCase = true)) {
        "glasmio.windows.shareDll must point to a share-enabled x64 BellCaption.dll"
    }
    tasks.named<ProcessResources>("processResources") {
        from(dll) {
            into("glasmio-window/windows/x64")
            rename { "glasmio-share.dll" }
        }
    }
}

// Source-built AppWindow, optional on Windows x64. This separate Gradle variant lets
// consumers stage the native resources without copying vendor products into the JAR.
val windowsX64 = System.getProperty("os.name").startsWith("Windows") &&
    System.getProperty("os.arch") in setOf("amd64", "x86_64")
val appWindowMode = providers.gradleProperty("glasmio.windows.native")
    .orElse(providers.gradleProperty("bell.windowsNative")).orElse("auto")
val appWindowSources = rootDir.parentFile.resolve("glasmio-window/src/desktopMain/native/windows/appwindow")
val appWindowBuild = layout.buildDirectory.dir("windowsAppWindow")
val appWindowResources = appWindowBuild.map { it.dir("resources") }
val appWindowNuGetPackages = providers.gradleProperty("glasmio.windows.nugetPackages")
val appWindowMSBuild = providers.gradleProperty("glasmio.windows.msbuild")
val buildWindowsAppWindow by tasks.registering(Exec::class) {
    description = "Builds the Windows x64 AppWindow bridge and its matching bootstrap resources."
    group = "build"
    inputs.dir(appWindowSources)
    inputs.property("nativeMode", appWindowMode)
    inputs.property("nugetPackages", appWindowNuGetPackages.orElse(""))
    inputs.property("msbuild", appWindowMSBuild.orElse(""))
    outputs.dir(appWindowResources)
    localState.register(appWindowBuild.map { it.dir("work") })
    onlyIf { windowsX64 }
    commandLine(buildList {
        addAll(listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-File",
            appWindowSources.resolve("build.ps1").absolutePath,
            "-BuildRoot", appWindowBuild.get().asFile.absolutePath,
            "-Mode", appWindowMode.get()))
        appWindowNuGetPackages.orNull?.let { addAll(listOf("-NuGetPackages", file(it).absolutePath)) }
        appWindowMSBuild.orNull?.let { addAll(listOf("-MSBuild", file(it).absolutePath)) }
    })
}
val windowsAppWindowElements by configurations.consumable("windowsAppWindowElements") {
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named<Usage>("glasmio-windows-appwindow-native"))
}
artifacts.add(windowsAppWindowElements.name, appWindowResources) {
    type = "directory"
    builtBy(buildWindowsAppWindow)
}
