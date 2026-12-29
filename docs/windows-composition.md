# Glasmio on Windows

**Minimum native material:** Windows 11 build 22621 (22H2). A Glasmio
client-chrome window must have a transparent Compose/Skiko surface for app
alpha to reveal the compositor. An ordinary opaque or decorated Swing
window does not satisfy that contract.

* Mica asks DWM for `DWMSBT_MAINWINDOW`, Acrylic for
  `DWMSBT_TRANSIENTWINDOW`. Both are real system-drawn materials, behind
  the window; the latter is intended for transient surfaces. Mica is a
  wallpaper-based material, not a view of other apps.
* Glasmio borrows its own displayable AWT window's HWND on the event
  dispatch thread using JNA. It probes composition and the documented DWM
  attribute and checks HRESULT and read-back. `AppliedCompositorOnly`
  describes API acceptance, **not** measured visibility or GPU backend.
  Accessibility, personalization, focus and power policy can change the
  resulting visual. A Windows high-contrast setting present at install
  time keeps the app fallback instead.
* The OS/runtime owns HWND styles, chrome, native frame margins,
  alpha presentation, resize and DPI. Skiko already creates its
  composition swap chain for transparent Direct3D windows; adding another
  composition target, toggling layered/no-redirection styles, or taking
  over swap chain resizing in this adapter could break that path. The
  adapter therefore changes only DWM attributes and does not invoke the
  undocumented older Mica/Acrylic APIs. If the previous dark-frame preference
  is readable, the dark option requests that DWM honor system dark mode.
  When uninstalled it restores its previous values on the same live peer.
* On Skiko v0.150.2 the transparent Direct3D path attaches a premultiplied
  swap chain to the **content** HWND. The distinct top-level HWND is
  Glasmio's DWM target. Skiko falls back to a non-transparent HWND swap
  chain if it cannot create the composition target. A DWM success
  HRESULT alone cannot distinguish the opaque Skiko fallback. Do not
  force a software/opaque renderer for a native material validation.

## What Glasmio shaders can read

The existing Compose scene and its Skia layers are the shader inputs;
where the host renderer is GPU-backed they can stay on that render path.
The system-owned material is then composited behind those layers. It
is deliberately **not** read back, captured, approximated as sampled
pixels, or represented by a GPU texture handle in the Glasmio API.

Win32 host backdrop brushes feed compatible Windows Composition effects
inside their own compositor. They are not an export API for the final
DWM material or its pixels to a Skia shader. Direct3D resource sharing
instead requires a texture created for sharing by a producer we own,
compatible adapters/resource formats, and explicit synchronization.
Glasmio does not extract Skiko's private D3D12 device/resources or assume a
D3D11 DXGI handle can be imported by that live Skiko renderer. No capture APIs,
screen/window copying, or new cross-API sharing path are used.

## Reproduce on Windows

Run the Glasmio Desktop sample on a Windows 11 build 22621+ interactive
desktop. Check that an alpha-clear region reveals the chosen material but
overlay glass samples only the app's preceding layer. Toggle both materials
and None, light/dark, focus, high contrast and Windows Transparency effects.
Resize, move between mixed-DPI displays, then close and reopen. Repeat on an
older build to check app-only fallback; verify the app still paints readable
content under a renderer without working per-pixel transparency.

A separate diagnostic exercises the native Windows GPU path without
Compose, with a hardware D3D11 device, DirectComposition, and a
premultiplied app swap chain. From the repository root in a Visual Studio
Developer PowerShell with the Windows SDK:

```powershell
cl /nologo /std:c++17 /EHsc glasmio-window/src/desktopTest/native/windows-composition.cpp /link /OUT:windows-composition.exe d3d11.lib dcomp.lib dxgi.lib dwmapi.lib d3dcompiler.lib user32.lib
.\windows-composition.exe
```

It verifies by reading its own unpresented swap-chain buffer: shader
samples of our uploaded texture differ and maintain correct alpha; the
clear area has zero alpha. This is not a readback of DWM. Press M for
Mica, A for Acrylic, N for None, Escape to close. Inspect the material
behind the transparent area separately; as a driver/style comparison
run again with `--no-redirection`. The native diagnostic owns its own
HWND, margins, and swap chain; it is not installed alongside Skiko and
is not built or shipped by the production Gradle tasks.

Cloud checks use Linux and cannot run an actual HWND or confirm the visual
result. The Kotlin DWM lifecycle tests exercise attribute values and
rollback with a fake binding. The native executable is cross-built, not a
Windows execution result.

## Primary references

* [Win32 backdrop types](https://learn.microsoft.com/en-us/windows/win32/api/dwmapi/ne-dwmapi-dwm_systembackdrop_type) and [DWM attributes](https://learn.microsoft.com/en-us/windows/win32/api/dwmapi/ne-dwmapi-dwmwindowattribute)
* [DXGI composition swap chain](https://learn.microsoft.com/en-us/windows/win32/api/dxgi1_2/nf-dxgi1_2-idxgifactory2-createswapchainforcomposition)
* [Skiko v0.150.2 Direct3D redrawer](https://github.com/JetBrains/skiko/blob/v0.150.2/skiko/src/awtMain/cpp/windows/directXRedrawer.cc)
* [Windows Composition host backdrop brush](https://learn.microsoft.com/en-us/uwp/api/windows.ui.composition.compositor.createhostbackdropbrush)
* [D3D11 resource-sharing flags](https://learn.microsoft.com/en-us/windows/win32/api/d3d11/ne-d3d11-d3d11_resource_misc_flag)

## Mixed host/app effects (standalone WinRT validation)

The diagnostic `windows-host-mix.cpp` tests a *single* owned
`DesktopWindowTarget` using Windows.UI.Composition. It enables the
documented Win32 host-backdrop flag and disables the separate DWM
Mica/Acrylic window material so the host is not painted a second time.

1. `CreateHostBackdropBrush()` is the external **pre-window** source; it
   does not include this window's already-drawn content, or promise the
   finished DWM Mica/Acrylic material. Windows controls refresh and
   fallback through the compositor; app code does not poll or read its
   pixels. User transparency settings, OS decisions and power policy can
   affect the source. Microsoft does not specify a refresh-latency bound.
2. `CreateCompositionSurfaceForSwapChain()` attaches the test's
   premultiplied D3D11 app surface. A moving color-bar pattern is rendered
   on that GPU surface to distinguish live app input from the host.
3. The v5 diagnostic builds an opaque sharp branch and an opaque Gaussian
   branch from the mixed source. Mode 3 composites the blurred branch over
   the sharp branch with a native opacity mask. This is a blend of two
   fixed blur strengths, not a variable-radius Gaussian or Glasmio's SkSL
   optics. The safety base can alter appearance if HostBackdrop is
   translucent. The earlier single-effect gradient trial remains on key 6
   only: its factory accepted the graph on a real Windows machine, but it
   rendered transparent. A `LayerVisual.Effect` cannot consume HostBackdrop.
4. A future owned Skiko D3D12 producer could render the already-ordered
   application scene into **its own** compositor-visible DXGI swap chain.
   Skiko exposes construction from D3D12 context/resources, but Glasmio
   does not own or receive the required resource/queue from a stock
   ComposeWindow's presenter. This involves a custom render host and
   synchronization, not merely getting a window handle. The earlier
   Skia glass layers must be composed into the app source once before the
   native effect. That app source will not contain prior Windows native
   effects; `CreateBackdropBrush()` may refer to preceding visuals in
   the compositor tree, but is a different source than the pre-window
   HostBackdropBrush. Do not overlay a full native replacement effect
   over an already presented transparent app frame: it can draw source
   content twice. Use an owned presentation target or verified disjoint
   replacement regions with explicit ordering.

Build with the Windows 11 22621+ SDK in a Visual Studio Developer
PowerShell; no WinUI, Win2D, screenshot API or Windows App SDK package
is required. The SDK may need an explicit C++/WinRT include path:

```powershell
$cppwinrt = Join-Path $env:WindowsSdkDir "Include\$($env:WindowsSDKVersion.TrimEnd('\'))\cppwinrt"
cl /nologo /std:c++20 /EHsc /I"$cppwinrt" glasmio-window/src/desktopTest/native/windows-host-mix.cpp /link /OUT:windows-host-mix.exe d3d11.lib dxgi.lib dxguid.lib dwmapi.lib user32.lib windowsapp.lib CoreMessaging.lib
.\windows-host-mix.exe
```

On the interactive desktop, put a high-contrast window behind the test.
Move that window, move the test window, and look through its transparent
areas. Press **1**, **2**, **3** to select sharp mixed output, uniform blur
and the top-to-bottom mask. **0** tests a solid visual, **4** the direct
surface, **5** host-only and **6** the unsupported old single-effect
experiment. **Space** pauses the app pattern without intentional changes
to the external backdrop; **Escape** closes the test.
Compare the bars and the external backdrop separately. Check resizing,
mixed DPI, and transparency effects disabled. If the OS rejects the
Win32 attributes, effect graph, surface bindings or presentation, the
probe reports an HRESULT rather than simulating a successful result.

This is not enabled in Gradle and is not a supported Glasmio feature.
Even a visible result on Windows with this probe does not establish
stock Skiko interoperation, exact Mica/Acrylic sampling, or support
for arbitrary composition shaders. That remains a separate experiment.

Primary references: [HostBackdropBrush contract](https://learn.microsoft.com/en-us/uwp/api/windows.ui.composition.compositor.createhostbackdropbrush),
[Visual Layer for Win32](https://learn.microsoft.com/en-us/windows/uwp/composition/using-the-visual-layer-with-win32),
[DXGI to Composition surface](https://learn.microsoft.com/en-us/windows/win32/api/windows.ui.composition.interop/nf-windows-ui-composition-interop-icompositorinterop-createcompositionsurfaceforswapchain),
[Composition effect chains](https://learn.microsoft.com/en-us/windows/apps/develop/composition/composition-effects),
[LayerVisual.Effect input restriction](https://learn.microsoft.com/en-us/uwp/api/windows.ui.composition.layervisual.effect),
and [Skiko Direct3D context](https://jetbrains.github.io/skiko/skiko/org.jetbrains.skia/-direct-context/-companion/index.html).

Microsoft's [Visual Layer external-content boundary](https://github.com/MicrosoftDocs/windows-dev-docs/blob/docs/hub/apps/develop/composition/visual-layer.md#external-content)
is explicit: a brush in front of WinUI MicaBackdrop or DesktopAcrylicBackdrop
does not sample those external pixels. The WinAppSDK target's brush property
is not an API for obtaining the compositor's already-rendered texture.

Open-source references, inspected but not imported:
[Avalonia's WinUI-composited window surface](https://github.com/AvaloniaUI/Avalonia/blob/main/src/Windows/Avalonia.Win32/WinRT/Composition/WinUiCompositedWindowSurface.cs)
owns the renderer/compositor boundary and controls the swap chain or
drawing surface. In contrast, [CompositionMaterial.Avalonia](https://github.com/HelloWRC/CompositionMaterial.Avalonia)
inserts native material visuals beneath framework content using private
framework APIs and is not a proof of jointly sampling that separate
content. [Microsoft's Win32 Visual Layer samples](https://github.com/microsoft/Windows.UI.Composition-Win32-Samples)
illustrate creating an owned composition target.

## Opt-in Glasmio Host Acrylic

`WindowMaterial.HostAcrylic` requests a compositor-owned **host backdrop
blur and tint**, not stock `WindowMaterial.Acrylic`. The graphics tree is
WinRT Windows.UI.Composition, using `CreateHostBackdropBrush`, a Gaussian
and a color tint. It targets only a displayable, transparent Direct3D
SkiaLayer in the Glasmio-created window. The native module verifies that
the content HWND is a child of that exact window in the current process.
It creates a lower DesktopWindowTarget on that HWND; Skiko keeps its own
top target. No HWND on another process, system registry policy, global
DWM changes, readback, hooks, or graphics-resource extraction are used.
A dedicated native DispatcherQueue owns the tree and closes it on detach.

The mode needs Windows 11 22H2+ x64 and the optional x64 DLL. The Win32
adapter enables the host brush for this top-level window and disables
stock DWM material while the native tree is installed. The host flag is
reserved by this Glasmio-owned window and restored to its previous value
when readable, otherwise to its default disabled state. The stock material
must be readable and is restored on detach. The native tint tracks light
and dark theme, and the visual and blur scale use current Win32 client
size and DPI. Platform policies may still replace the host backdrop.
Do not interpret an accepted attachment as verified visible pixels:
in particular, the stock Skiko backend can fall back to an opaque surface.

The native brush is **background only**. Neither stock Skiko app frames
nor its D3D12 queue/swap chain is handed to it. Glasmio glass above it still
samples only the app-owned Compose layers; this mode does not combine
system and app pixels into one shader input or promise progressive
refraction of the host. Maintenance of a separate user HWND branch is
out of scope.

### Build and select

In a Visual Studio Developer PowerShell with Windows SDK 22621 or newer:

```powershell
$cppwinrt = Join-Path $env:WindowsSdkDir "Include\$($env:WindowsSDKVersion.TrimEnd('\'))\cppwinrt"
cl /nologo /LD /std:c++20 /EHsc /I"$cppwinrt" glasmio-window/src/desktopMain/native/windows/glasmio-host-acrylic.cpp /link /OUT:glasmio-host-acrylic.dll dxguid.lib user32.lib dwmapi.lib windowsapp.lib CoreMessaging.lib
$env:GLASMIO_WINDOWS_HOST_ACRYLIC_DLL = (Resolve-Path .\glasmio-host-acrylic.dll).Path
.\gradlew.bat -p desktop :desktop-sample:run --args="--window-composition"
```

A verified prebuilt matching DLL may be passed instead through the same
environment variable or the standalone build's
`-Pglasmio.windows.hostAcrylicDll=<absolute path>`. Packaging is explicit;
normal Gradle builds, stock Mica/Acrylic, macOS, and Android need no DLL or
Windows SDK. A missing DLL or unsupported renderer leaves the app fallback
without claiming an active host brush.

In the native-window sample select HostAcrylic, try mixed DPI and resize,
change theme, then switch to stock Mica/Acrylic and None to check that
attachments are released. This HWND integration is not certified by the
standalone HostMix test. The cross-built x64 PE and the JVM boundary may
be checked on Linux; native visibility still requires real Windows.

### Windows visual observations

On an interactive Windows run with NVIDIA adapter 10DE:28A0, diagnostic v4
showed the solid visual, direct application surface, host-only blur, and
both sharp and uniform-blur mixed modes. Its single-effect four-name
gradient accepted compilation but rendered transparent. Diagnostic v5
made mode 3 unconditionally select the separate native opacity mask with
two opaque mixed branches; the user confirmed that result was correct.

This validates the standalone probe's public host + owned test GPU surface
and mask, not an exported system texture, stock Skiko content as an effect
input, exact refraction, or the Bell lower-target pilot.


### Native Windows caption for a transparent Direct3D canvas

A caller can bind `rememberWindowsNativeCaption(dark)` on the same main
`FrameWindowScope`. One rectangular Win32 top-level HWND has the actual
DWM border, caption and system buttons; the existing Skiko child retains
its independent alpha-capable Direct3D surface and focus. This uses the
[Microsoft custom frame contract](https://learn.microsoft.com/windows/win32/dwm/customframe):
keep caption/resize styles, extend the DWM frame, retain a non-client
edge and ask DWM first for non-client button hit testing. The native
target is checked before switching the UI from client to system buttons.
System corner/shadow policy still applies: e.g., snapped and maximized
shapes intentionally differ, and VM/RDP can affect native appearance.
The alternate client frame is restored when attachment cannot be verified.

This is not an arbitrary native-button placement API. Windows chooses
system button geometry; mirrored captions are measured in the actual
left/right position. `WindowsCaptionSafeArea` contains the actual button
rectangle and reserved physical-pixel edges in the Skiko canvas; the host
converts those physical pixels once at the current Compose density.
Resize, display DPI, orientation, focus and maximize events refresh the
measurement. Hidden/minimized windows do not publish invented bounds.
Native buttons and drag are for the top strip; place interactive app
controls outside the returned exclusion. No polling while settled.

When this frame is maximized, Win32 still owns the outer window placement,
restore rectangle, Snap and native taskbar behavior. The custom client
calculation removes the title strip only and bounds the resulting viewport
by the target monitor's work area (see [GetMonitorInfo](https://learn.microsoft.com/windows/win32/api/winuser/nf-winuser-getmonitorinfow)).
The host compositor and content use the actual child client size, not the
outer window's invisible resize border. No extra desktop-wide work-area
or monitor-sized layout is applied to the Compose scene. On maximize and
restore, the frame extension follows the new placement; Windows still
chooses corner/shadow behavior. The normal floating window's client rule
and DWM button hit tests are unchanged. Rebuild the optional native DLL
from this source to exercise the change.

The portable geometry check is:
```sh
c++ -std=c++17 -Wall -Wextra -Werror glasmio-window/src/desktopTest/native/windows-caption-geometry.cpp -o /tmp/glasmio-caption-geometry
/tmp/glasmio-caption-geometry
```
On a Windows desktop, check maximize, minimize/restore, Snap, return to
the original floating size, and switching from a 100% to a 150%/250%
monitor. Use a visible taskbar and separately check auto-hide reveal; the
bridge does not reserve a synthetic auto-hide strip or move the taskbar.
Caption buttons must still be clickable and foreground controls must
clear them while the player background fills the actual client viewport.
A portable geometry test does not verify taskbar interaction, shadows,
or pixels on a Windows machine.

The caption code controls only the caller-owned top-level HWND and its
verified Skiko child. Do not apply it to Popup/Dialog HWNDs or add a
second frame owner. It does not access DWM internals or capture textures.
`rememberWindowsMainWindowMaterial(Mica, dark)` uses public documented
[DWMSBT_MAINWINDOW](https://learn.microsoft.com/windows/win32/api/dwmapi/ne-dwmapi-dwm_systembackdrop_type)
on Windows 11 22H2+; a valid attachment still honors system backdrop
policy. Keep the clear host separate from glass: system pixels remain
unsampleable by app shaders and the transparent region of the app reveals
the native material instead.
