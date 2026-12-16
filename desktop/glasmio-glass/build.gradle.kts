dependencies {
    api(project(":glasmio-core"))
    api(project(":glasmio-icons"))
}
// HardwareBuffer capture and Android Window HDR policy do not run on Skia Desktop.
kotlin.sourceSets.getByName("main").kotlin.exclude(
    "**/DetachedBackdropCapture.kt", "**/DetachedSharedBackdrop.kt", "**/render/GlassDynamicRange.kt",
)
