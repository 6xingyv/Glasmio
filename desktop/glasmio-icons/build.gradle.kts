// The Android-only SFCompose renderer has no JVM artifact. Desktop uses Skia
// with an optional host font and the same Material vector fallback.
kotlin.sourceSets.getByName("main").kotlin.exclude("**/GlasmioSfComposeAssets.kt", "**/SfComposeIcon.kt")
dependencies {
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
}
