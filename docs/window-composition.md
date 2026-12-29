# Desktop window composition

Run from the root with JDK 21 or newer:

```sh
./gradlew -p desktop :desktop-sample:run --args="--window-composition"
./gradlew -p desktop :glasmio-window:test :glasmio-glass:test
```

On Windows use `gradlew.bat`; on macOS install Xcode Command Line Tools for
the optional AppKit bridge. The Gradle build detects the Mac toolchain;
`-Pglasmio.macos.native=true` requires the native build, and
`-Pglasmio.macos.native=false` skips it. A host application may provide a
separately signed dylib with `-Dglasmio.window.macos.library=/absolute/path`.

The demo contains scrolling bands, two overlapping glass surfaces, an
in-window popup, a progressive top blur and controls to switch theme and
available system materials. “App base” adds a clearly labeled, app-owned
translucent gradient behind the scrolling content; both filters mix it with the
content above it. It is not a mock system material or a capture of the desktop. It uses `GlasmioWindow` in client-chrome mode;
the original desktop sample runs without an argument.

## Paint order and ownership

`GlasmioWindow` is a regular Compose Desktop window with caller-defined content,
window state and optional client title bar. Choose system chrome for the
regular decorated window; requests for a native translucent base require
client chrome. The bundled client title bar covers dragging, minimize,
maximize/restore and close. It is not a replacement for native snap layouts
or native caption controls.

Supply `WindowSceneLayer`s in back-to-front paint order, with a unique stable
key per layer. Inside each layer, `GlassSurface` and progressive backdrop
effects pick up the lower app layers through the existing glass and blur
composition locals (or pass the provided `Backdrop` explicitly). Place a
floating card or toolbar in a layer above the scrolling page. A subsequent
layer sees that card's rendered material and foreground, not just its raw
background. Use the final `foreground` for an in-window popup that samples
the complete preceding app scene without being included in its own sample.
Compose modifiers, scrolling and clips within a layer are retained. The
layer list defines ordering between planes; use normal Compose z ordering
inside a plane. Promote siblings to separate ordered planes when exactly one
of them must appear in the other's samples. Arbitrary external native
surfaces and separate OS popup windows are not transparent sources.

App planes retain display lists, not bitmap snapshots. Replaying their
prefix uses the existing backdrop transforms, source revision and viewport
sizing. Only the existing material passes allocate bounded textures for
filtering. There is no window-sized readback/copy loop or second swap chain
in the framework. A lower plane changing can invalidate its dependent glass
above; no claim is made for exact per-dirty-pixel invalidation or native GPU
frame times.

## Compositor boundary

On Windows 11 the bridge asks DWM for Mica or Desktop Acrylic. On macOS
it installs an AppKit visual effect under Skia content. The platform
material is the actual OS-owned base, not a fake image or sampled wallpaper.
Only app-owned layers are available to Skia. A system material can show
through translucent app pixels, but is not itself refracted or progressively
blurred by app glass. When the material is off or cannot be installed, the
fallback surface is part of the app's sampleable layer graph. To supply an
actual sampleable mixed base, pass `sampleableBase` with app-owned content.
It is drawn once below the page and participates in both filters. The sample
uses a gradient; use an explicit image, video frame or shader from your own
renderer if those pixels should be part of the optical effect.

There is **no exact native + app mixed sampling** with this Skia pipeline.
[Microsoft explicitly says the app cannot read pixels from a HostBackdropBrush](https://learn.microsoft.com/en-us/uwp/api/windows.ui.composition.compositor.createhostbackdropbrush).
It can feed [supported compositor effects](https://learn.microsoft.com/en-us/windows/apps/develop/composition/composition-effects),
not supply a source texture to SkSL. Microsoft's [Visual Layer source documentation](https://github.com/MicrosoftDocs/windows-dev-docs/blob/docs/hub/apps/develop/composition/visual-layer.md)
also explicitly says Acrylic placed over Mica or Desktop Acrylic samples
transparent black, not the earlier system material. A pre-window
HostBackdropBrush with a composition surface and effect brush is an
alternative compositor renderer, not an import of the window's DWM backdrop.
A gradient mix of two constant blur radii is not Glasmio's variable-radius
blur. Microsoft's [Win2D displacement map reference](https://microsoft.github.io/Win2D/WinUI2/html/T_Microsoft_Graphics_Canvas_Effects_DisplacementMapEffect.htm)
explicitly excludes Windows.UI.Composition. On macOS
[`NSVisualEffectView` draws behind the view or behind the window](https://developer.apple.com/documentation/appkit/nsvisualeffectview/blendingmode-swift.property).
Placing a within-window effect above app content may blur that content as a native view.
It neither exposes the effect output to Metal nor runs Glasmio's existing filters.
[`CALayer.render(in:)`](https://developer.apple.com/documentation/quartzcore/calayer/render%28in%3A%29)
renders a layer tree, not the WindowServer-composited material.

`WindowCompositionState.samplesSystemMaterial` is always false.
`AppliedCompositorOnly` means the OS call succeeded, not that a particular
OS policy, Skiko renderer, or desktop session was observed displaying
translucency. This path uses no screen capture service or private compositor
interfaces. See [DWM proof and verification](windows-composition.md) and
[the AppKit bridge](../glasmio-window/src/desktopMain/native/macos/README.md)
for the API and texture evidence.

## Upstream examples checked

* Microsoft's [native swap-chain/Visual Layer sample](https://learn.microsoft.com/en-us/windows/win32/comp_swapchain/comp-swapchain-examples)
  and [brush source example](https://github.com/MicrosoftDocs/windows-dev-docs/blob/docs/hub/apps/develop/composition/composition-brushes.md)
  show how to host app-owned surfaces and apply a compositor effect. They
  do not expose the OS material to the application. One owned target should
  paint the chosen source once, not duplicate the Skiko window on another
  visual. The stock Skiko swap chain is not the integration API.
* Electron's [native macOS implementation](https://github.com/electron/electron/blob/main/shell/browser/native_window_mac.mm#L1348-L1367)
  (MIT) places its BehindWindow visual effect below the content hierarchy.
  The [Cocoa CustomWindowBackgroundDemo](https://github.com/Aaron-212/CustomWindowBackgroundDemo/blob/main/CustomWindowBackgroundDemo/BackgroundViewController.swift#L34-L72)
  (MIT) swaps an AppKit material or a macOS 26 native glass view as window
  background: neither gives the application a sampler for the result.
* [ComposeWindowStyler](https://github.com/MayakaApps/ComposeWindowStyler)
  (Apache-2.0) styles the Compose HWND and supports native system backdrops
  as window styling. That is a separate job from composing app/source textures.
  [Compose Desktop Native](https://github.com/bitsycore/compose-desktop-native)
  (MIT) owns native SDL windows, but its Windows backend is OpenGL; it is not
  a drop-in Direct3D composition target for this JVM window.

These are reference implementations and documentation only; no external
code from them was copied into this module.

## Native check

On Windows, compare Mica, Acrylic and None under the same client renderer.
Behind the demo, move a contrasting window, then resize and drag the demo
across screens with different DPI. The app's scrolling bands must stay
aligned under overlapping glass; Acrylic should change with the background
window, not appear in the refracted app texture. Check dark mode, focus,
close/reopen, a second app window, and disabled transparency/fallback.
On macOS run the AppKit probe described above, then repeat the demo with
Vibrancy and None. Pay particular attention to inactive windows, display
scale, modal input, and the system Reduce Transparency setting. No native
desktop result should be inferred from a Linux raster render.
