# AppKit window material

The macOS adapter installs an `NSVisualEffectView` beneath the host's Skia
content. It never changes the AWT peer, content view, window decorations or
transparency. The Compose host must create a transparent, undecorated window.
The bridge takes the public Compose window handle (an `NSWindow` on macOS) on
the AWT event dispatch thread, resolves it in this process's AppKit windows,
then installs/removes only its own view on the AppKit main thread. The effect
is a sibling immediately below the AWT content view, not a child: the
[OpenJDK AWT view](https://github.com/openjdk/jdk21u/blob/master/src/java.desktop/macosx/native/libawt_lwawt/awt/AWTView.m)
can host an externally managed layer, and [AppKit disallows putting subviews
inside layer-hosting views](https://developer.apple.com/documentation/appkit/nsview/wantslayer).
AppKit
changes its state with window activation and sizes/tracks the effect in
window points. It follows the theme supplied by the host. The bridge is built
for macOS 11 or newer, uses public AppKit APIs, and respects system accessibility
settings. It does not emulate Windows Mica or Acrylic on macOS.

## Build and verify on a Mac

From the checkout root, with JDK 21, the Xcode Command Line Tools and a graphical
session:

```sh
bridge=glasmio-window/src/desktopMain/native/macos
sh "$bridge/check.sh"
sh "$bridge/build.sh" "$PWD/glasmio-window/build/native-resources"
```

It builds one architecture for the running JDK/host; set
`GLASMIO_MACOS_ARCH=arm64` or `GLASMIO_MACOS_ARCH=x86_64` when preparing the other
architecture. To use a separately packaged/signed library, set
`-Dglasmio.window.macos.library=/absolute/path/libglasmio_window_macos.dylib`.
A hardened runtime with library validation needs a dylib signed for that host.
Don't disable library validation as a substitute for signing.

In the Compose Desktop sample open the transparent material demo with Vibrancy.
Place another colorful window behind it, then move and resize the demo. Only
the native base should respond to the other window; Glasmio's lenses should
refract moving app-owned artwork. Check the effect in a second app window,
resize and move to a monitor with a different scale, change theme, switch
focus, turn off Vibrancy, and close/reopen. Native controls must remain
clickable and the inactive window must follow AppKit's material behavior.
The AppKit probe checks install/resize/appearance/remove without capturing
window pixels. Visual ordering and alpha on the actual Compose/Metal window
require the live demo; Linux and the AppKit probe alone do not verify that.

## Why there is no AppKit texture to sample

[AppKit's visual-effect view](https://developer.apple.com/documentation/appkit/nsvisualeffectview)
blends either windows behind this one (`behindWindow`) or content already
behind the effect in this window (`withinWindow`). The latter is useful for a
native toolbar above content; switching the base to `withinWindow` does not
make the OS material available as a Metal texture, or blur content submitted
later above it. AppKit foreground vibrancy is a native view opt-in and does
not propagate into arbitrary Skia drawing.

In [Skiko 0.150.2's Metal redrawer](https://github.com/JetBrains/skiko/blob/v0.150.2/skiko/src/awtMain/objectiveC/macos/MetalRedrawer.mm),
the renderer adds a `CAMetalLayer` under the JAWT layer. The [Metal context
handler](https://github.com/JetBrains/skiko/blob/v0.150.2/skiko/src/awtMain/objectiveC/macos/MetalContextHandler.mm)
wraps that layer's current drawable texture, which is the app's render target
before Core Animation combines the AppKit material and the window's other
layers. Importing an app-owned `MTLTexture` therefore doesn't expose the
compositor result. This adapter does not access private APIs, change Skiko's
device, allocate readback textures, query other apps, or capture the desktop.
`AppliedCompositorOnly` reports a successfully attached native effect, not
sampleable pixels or guaranteed translucency under every system policy.

## Mixed native layers probe (not a production blur path)

On a physical Mac in a graphical session, run:

```sh
sh glasmio-window/src/desktopMain/native/macos/probe-layers.sh
```

The probe creates two windows in this process. The rear window has orange and
purple horizontal stripes. The front window stacks the **same production
behind-window view**, a **Metal drawable** with green and blue vertical stripes
and a fully transparent right half, and an **AppKit within-window visual
effect**. The top native controls are independent of the effect and toggle each
plane. No display capture, layer readback, or private filtering API is used.

1. Compare **In-window** off/on on the left to see whether AppKit blurs the
   earlier, layer-hosted Metal drawing. The visible render outside the panel
   serves as the control.
2. With **Base** on, toggle **In-window** on the transparent right half; move
   the foreground window over different areas of the rear stripes. Then turn
   **Base** off and repeat. This distinguishes the earlier native material
   itself being sampled by the upper effect from simply being visible
   underneath it. Compare the boundary between left and right as well.
3. Toggle **App stripes** to completely remove the Metal plane. Try **Alpha
   mask** to see the standard material feather away. Repeat with Reduce
   Transparency enabled and disabled, and record the macOS version.

An AppKit in-window material overlays earlier app content; Apple does not
promise that it can feed on the *already externally composited* pixels of a
behind-window material. A tint or transparency change alone is not evidence
of reblurring those pixels. That behavior requires a real Mac visual test
and is not claimed here. Even if this layering makes the desired visual
effect, it would still leave both native effects in Core Animation/AppKit,
not in a texture that the application can reuse.

The public [maskImage](https://developer.apple.com/documentation/appkit/nsvisualeffectview/maskimage)
controls coverage, not the material's blur radius. Fading one blurred result
out over the original image is not a spatially varying Gaussian. The public
[CALayer backgroundFilters](https://developer.apple.com/documentation/quartzcore/calayer/backgroundfilters)
filter content behind a layer, without exposing that input image or the
compositor output as a texture. Adding Core Image filters can move drawing
in-process ([AppKit layerUsesCoreImageFilters](https://developer.apple.com/documentation/appkit/nsview/layerusescoreimagefilters));
it is not an API to import the WindowServer material. Likewise,
[render(in:)](https://developer.apple.com/documentation/quartzcore/calayer/render(in:))
draws the layer tree into a CGContext, not the finished WindowServer scene.
The app's CAMetalDrawable texture is still only a Metal render target. To
preserve custom displacement and progressive blur, keep those effects on
application-owned pixels unless a platform exposes a real sampleable source.

## Safe area for native caption content

A caller-owned, **decorated** Compose window can use
`rememberMacTrafficLightBounds(extendContent = true)`. The Mac JDK's
[full-window-content client properties](https://github.com/openjdk/jdk21u/blob/master/src/java.desktop/macosx/classes/sun/lwawt/macosx/CPlatformWindow.java)
let the sidebar **surface** fill the top-left client area while AppKit still
owns the real traffic lights. The bridge measures visible standard-button hit
rectangles using public AppKit coordinate conversion and publishes only their
clipped client bounds. Backing pixels are converted once to Compose dp. Apply
those bounds only to the intersecting header buttons and text. Keep lower
sidebar rows and the glass/background at full width.

The provider watches window resize, backing scale, screen, active state,
minimize and fullscreen changes. It returns null when there is no overlapping
system caption. If the dylib cannot load, the existing title bar is not
changed. Ordinary fullscreen does not shift the app layout when a transient
system title bar appears. This does not create, move, hide or recolor traffic
lights; native chrome controls and material composition remain AppKit's
responsibility. Host content extending under the title bar is opt-in.

### Zoom / full-screen acceptance

Native Zoom or Restore changes the available window size, not the title bar
policy. Keep the existing AppKit border and read the visible buttons again.
There is no extra fixed maximize inset. Native fullscreen suppresses the
layout exclusion (including the transient revealed system title bar); a
return to windowed or zoomed state recomputes it. Check both standard-size
directions via the traffic-light button's Zoom command, then actual macOS
fullscreen and its Exit Full Screen command. While playing, the glass and
sidebar backgrounds should always cover the client, and navigating/restoring
must not restart the player composition or reset page position.

## System sharing picker

`showMacWindowSharePicker` uses the same dylib from any visible Compose window.
It anchors AppKit's `NSSharingServicePicker` to that window's content view.
The picker accepts plain text or an HTTP(S) URL, and the user chooses a service.
Rebuild any separately packaged dylib to pick up the new entry point; an older
library returns unavailable without writing to the clipboard.
