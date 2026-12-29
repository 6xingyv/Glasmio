# Windows AppWindow caption adapter (opt-in A/B)

This is a source-only, standalone optional Glasmio DLL. It uses AppWindow on the current same-process decorated top-level HWND; never calls the old DWM caption/HostAcrylic implementation, never intercepts hit tests, resize messages or title-bar paint, and never changes window styles. The per-window WndProc forwards all original messages and dispatches only app-queued requests using a registered message + generation. No global hooks, WinUI XAML, JNI changes, or change of Skiko renderer.

## Build-only input

Windows x64, VS 2022 v143, Windows SDK 10.0.26100, existing registered desktop Framework 1.8 (for eventual use, not compilation) and the matching official side-by-side Microsoft.WindowsAppRuntime.Bootstrap.dll. Project-local SDK reference packages: Microsoft.WindowsAppSDK 1.8.260921001 and CppWinRT 2.0.250303.1 (same as the independently compiled standalone prototype).

    $cache = '<approved local package-cache directory, no spaces for the first build>'
    $cpp = Join-Path $cache 'microsoft.windows.cppwinrt\2.0.250303.1\bin\'
    msbuild .\BellCaption.vcxproj /restore /p:Platform=x64 /p:Configuration=Release "/p:RestorePackagesPath=$cache" "/p:CppWinRTPath=$cpp" /nologo

No privileged install, side effects or test launch are performed by building. Prefer an already populated cache. On an unconfigured environment an explicit restore can download referenced packages (the SDK metapackage includes unrelated build refs). The DLL and official x64 Bootstrapper must be siblings in an application-private directory. Bootstrapper attempts only the existing Framework 1.8, without dialogs/installation. The AppWindow caption opt-in and explicitly requested Windows sharing load the bridge on demand. Do not copy or replace Windows system files. No Microsoft binaries are supplied here. Distribution beyond this source test must comply with Microsoft's packaged terms.

## Integration/debug contract

Bell's experimental flag is BELL_WINDOWS_APPWINDOW_CAPTION=1. Windows-only and mutually exclusive with legacy native caption, HostAcrylic and sidebar Mica knobs on this parent window. In this branch the AWT frame is still decorated and opaque. GLASMIO_WINDOWS_APPWINDOW_CAPTION_DLL (or JVM system property glasmio.windows.appWindowCaptionDll) is an explicit absolute path to the newly built BellCaption.dll. Without the flag, the existing path is untouched. Without a usable DLL, registered framework or matching COM/owner state, Windows draws the default ordinary header and Bell makes no special title padding. No dependency is forced on stock Bell.

See native staged HRESULT (BellCaption.h) and cached window metrics in INFO logs; a native accepted layout says only that APIs supplied insets. For eventual interactive A/B, verify actual system Min/Max/Close, hover Snap (Win11), drag/double-click, width, fractional DPI, maximize/restore and normal fallback. Do not run anything from the patch's build step. A separate ordinary Win32 test reached READY at 144 DPI with right inset 207 physical px; that evidence does not establish correct caption pixels or events on AWT/Skiko.

Bell's first strip draws only non-interactive title text, uses the SDK's native default caption drag and registers no interactive holes. The native API supports disjoint client drag/passthrough rectangles via glasmio_appwindow_caption_configure for later UI controls. It copies arrays before posting (PIDs/HWND validated locally, no pointer encoded in messages), clips to measured native button insets and does not synthesize system caption output. Left/right positions are physical, not start/end; Bell uses density-aware absolute padding. In this opt-in iteration avoid UI that intentionally needs full-bleed behind the testing title strip.

Pending/metrics refresh use the existing HWND's User32 pump; Kotlin queries only a cached snapshot. AppWindow and WinRT are touched only on the native owner thread, which need not be Java EDT. Teardown clears only our regions/extension using ResetToDefault. NCDESTROY releases rather than reconfiguring the dead window. A later WndProc in the same window's subclass chain is never removed. An owned Windows App SDK DispatcherQueue uses bounded owner-thread shutdown polling; the app-private DLL and successfully bound Framework remain resident until process exit. Repeat validation should use a new window and not unload one of these DLLs dynamically. Requested fallback with an explicit BELL_ROLLBACK error means the native reset could not be verified; do not stack another custom path on that peer.

## Windows system sharing

The same source DLL now exports `glasmio_appwindow_share`. It uses Inbox WinRT
`IDataTransferManagerInterop` on the Bell main HWND's existing thread, without
starting AppWindow or loading the Windows App SDK bootstrapper for sharing.
Windows x64 development builds can point the existing
`GLASMIO_WINDOWS_APPWINDOW_CAPTION_DLL` at the rebuilt DLL. If no external DLL is
set, a distribution may package the same DLL via
`-Pglasmio.windows.shareDll=<absolute path to the rebuilt BellCaption.dll>`.
Older DLLs keep their caption ABI, but lack system sharing; Bell offers explicit
copy instead. Sharing never sends content until the user selects a destination
in Windows. The share panel and recipient availability remain OS-controlled.

## Windows JVM Gradle build

On Windows x64, :glasmio-window:buildWindowsAppWindow builds from this
directory with MSBuild v143 and Windows SDK 26100. The compiled DLL, its
matching x64 Windows App SDK bootstrapper, and the SDK license are emitted
under the project's build/windowsAppWindow/resources; C++/WinRT and MSBuild
intermediates are kept under build/windowsAppWindow/work. Bell consumes the
glasmio-windows-appwindow-native Gradle variant and stages these same files
for both development runs and Compose application images. Other hosts do
not attempt the Windows build.

The default glasmio.windows.native=auto omits the bridge if its development
toolchain is missing. Set the property to true to require it or false to
disable it. glasmio.windows.msbuild and glasmio.windows.nugetPackages are
optional absolute overrides for an existing build tool and package cache.
Windows App Runtime 1.8 x64 remains an application runtime prerequisite;
the bootstrap DLL does not install it.

## Sampleable wallpaper material on Windows 11

The same DLL exposes the caller's own physical client/monitor geometry and
read-only local wallpaper information through documented IDesktopWallpaper.
It does not record the screen, export DWM pixels, log the wallpaper path, or
make the Windows accent/desktop settings writable. Glasmio's optional desktop
wallpaper brush approximates Mica with an in-memory, size-bounded blurred image
and the current theme tint. The host records it only as a private Glasmio
optical source. The native MicaController remains the visible window material.

Non-span placement follows the selected display and only its intersection with
the client. The wallpaper stays anchored to the original physical monitor;
offscreen portions do not rescale it or remove the visible optical source. The host maintains
its native/solid fallback when Windows disables effects or the wallpaper or
bridge is unavailable. Bell can set BELL_WINDOWS_SAMPLED_MICA=0 for native
Mica only. This is distinct from system Mica and doesn't sample other windows.

## Owned popup bounds

Owned menus and popovers stay in the intersection of Bell's client area and
the active monitor work area. Their glass samples the app's own backdrop;
the popup implementation does not capture the desktop or other windows.
