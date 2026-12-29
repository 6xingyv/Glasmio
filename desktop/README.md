# Glasmio for Compose Desktop

From the checkout root with a JDK 21 or newer, Python 3 for icon packaging,
a desktop font, and a graphical session for the sample:

```sh
./gradlew -p desktop clean build
./gradlew -p desktop :desktop-sample:run
```

On Windows use `gradlew.bat`. The independent build uses the existing wrapper but
does not load AGP, Android SDK, AndroidX source builds, or the Android sample.
`-p desktop` matters: the default build remains Android-only. Desktop libraries
target Java 21. Running the sample and tests selects the host's Compose Desktop
and Skiko binaries; no Android or native Apple symbol fonts are bundled.

## Layout

Each desktop project maps to the same named directory in the checkout root.
Library sources are shared from `src/main/java` and `src/main/kotlin`. A Kotlin
file in `src/desktopMain/kotlin` replaces only the matching relative path.
Platform-only exclusions are listed explicitly in the corresponding desktop
module's build file. Follow upstream changes in both copies of shadowed files.
Tests live in `src/desktopTest/kotlin`; portable upstream unit suites are also
included for core, glass, UI and scaffold. Classpath resources come from
`src/desktopMain/resources` and the existing UI/icon drawable directories.

Core uses the same theme, typography and shapes. Desktop probes Skia runtime
shaders and needs no Android-specific cutout repair. Pass an optional
`org.jetbrains.skia.Typeface` to `GlasmioIconProvider` for host-owned symbol
outlines; keep it alive while in use. The primary static monochrome icon path
reads the same selected SFCompose shards as Android and draws them in Compose
Desktop/Skia without the Android AAR. The host font and Material vectors are
fallbacks for names or features not available in the packed public catalog.
When built inside Bell, only `private:home` and `private:home.fill` are selected
from the separate SFCompose private catalog. See [third-party notices](../THIRD_PARTY_NOTICES.md)
before redistributing an app containing those assets.

Use `./gradlew -p desktop :desktop-sample:installDist` for a runnable host
distribution with dependencies. The individual library jars are not fat jars.
The Android publishing pipeline and release coordinates have not been changed.

## Runtime boundaries

* Glass uses Skia runtime effects and live Compose layers in an SDR window,
  not Android HardwareBuffer, detached-window capture or Android HDR APIs.
* Navigation uses the same Miuix Navigation3 UI fork as Android. Do not mix
  it with the stock Navigation3 UI jar: both define classes in the same
  namespace, with different transition and back-handler APIs.
* Contact geometry uses the Kotlin implementation by default, including in
  the sample. The desktop distribution does not build, load by default or ship
  `glasmio_liquid_menu_sdf`. An externally built host version of the Android
  JNI accelerator is unsupported. For development only, enabling it requires
  `-Dio.github.neoruaa.glasmio.enableExperimentalJni=true` **on the application
  JVM** and a matching host library. Three upstream tests skip without that
  accelerator. Its raw-field test expects a negative sentinel for empty
  exterior cells, while the current native code resolves it to a positive
  distance, as does the Kotlin drawing path.

For the optional layered window host and native material demo, see
[Desktop window composition](../docs/window-composition.md).
