// SPDX-License-Identifier: Apache-2.0
// Read only Windows' wallpaper file and placement. Never capture the desktop or query another app.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <shobjidl.h>
#include <roapi.h>
#include <wrl/client.h>
#include <winrt/Windows.UI.ViewManagement.h>
#include <cstdint>
#include <cwchar>
#include <memory>

namespace {
constexpr int GeometryWords = 12;

struct DpiScope {
    DPI_AWARENESS_CONTEXT previous = SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    ~DpiScope() { if (previous) SetThreadDpiAwarenessContext(previous); }
};

struct Apartment {
    HRESULT status = RoInitialize(RO_INIT_MULTITHREADED);
    ~Apartment() { if (SUCCEEDED(status)) RoUninitialize(); }
};

bool ownWindow(HWND owner) noexcept {
    DWORD pid{};
    return owner && GetWindowThreadProcessId(owner, &pid) && pid == GetCurrentProcessId()
        && GetAncestor(owner, GA_ROOT) == owner;
}

bool readGeometry(HWND owner, int32_t* out) noexcept {
    RECT client{};
    POINT origin{};
    MONITORINFO monitor{sizeof(MONITORINFO)};
    if (!ownWindow(owner) || IsIconic(owner) || !GetClientRect(owner, &client) ||
        !ClientToScreen(owner, &origin) || client.right <= 0 || client.bottom <= 0 ||
        !GetMonitorInfoW(MonitorFromWindow(owner, MONITOR_DEFAULTTONEAREST), &monitor)) return false;
    out[0] = origin.x; out[1] = origin.y;
    out[2] = client.right; out[3] = client.bottom;
    const auto& m = monitor.rcMonitor;
    out[4] = m.left; out[5] = m.top; out[6] = m.right; out[7] = m.bottom;
    RECT desktop = m;
    if (!EnumDisplayMonitors(nullptr, nullptr, [](HMONITOR, HDC, LPRECT bounds, LPARAM data) -> BOOL {
        auto& total = *reinterpret_cast<RECT*>(data);
        UnionRect(&total, &total, bounds);
        return TRUE;
    }, reinterpret_cast<LPARAM>(&desktop))) return false;
    out[8] = desktop.left; out[9] = desktop.top;
    out[10] = desktop.right; out[11] = desktop.bottom;
    return true;
}

struct FreeComString {
    void operator()(wchar_t* value) const noexcept { CoTaskMemFree(value); }
};

bool isLocalWallpaper(const wchar_t* path) noexcept {
    // The Shell normally returns a drive-qualified local path. Do not open UNC or
    // mapped-remote wallpaper files from Bell or silently follow a remote volume.
    if (!path || !path[0] || path[1] != L':' || path[2] != L'\\') return false;
    wchar_t volume[MAX_PATH]{};
    if (!GetVolumePathNameW(path, volume, ARRAYSIZE(volume))) return false;
    const auto type = GetDriveTypeW(volume);
    return type == DRIVE_FIXED || type == DRIVE_REMOVABLE || type == DRIVE_RAMDISK;
}

bool systemEffectsAllowed() {
    HIGHCONTRASTW highContrast{sizeof(HIGHCONTRASTW)};
    if (!SystemParametersInfoW(SPI_GETHIGHCONTRAST, sizeof(highContrast), &highContrast, 0) ||
        (highContrast.dwFlags & HCF_HIGHCONTRASTON)) return false;
    return winrt::Windows::UI::ViewManagement::UISettings().AdvancedEffectsEnabled();
}
}

// Client and display rectangles are all unvirtualized physical pixels.
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_wallpaper_geometry(
    HWND owner, int32_t* geometry, int32_t words) noexcept {
    if (!geometry || words != GeometryWords) return E_INVALIDARG;
    DpiScope dpi;
    if (!dpi.previous) return E_NOTIMPL;
    return readGeometry(owner, geometry) ? S_OK : E_FAIL;
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_wallpaper_source(
    HWND owner, int32_t* metadata, int32_t words, wchar_t* path, int32_t pathChars) noexcept {
    if (!metadata || words != GeometryWords + 2 || !path || pathChars <= 1) return E_INVALIDARG;
    *path = L'\0';
    DpiScope dpi;
    if (!dpi.previous) return E_NOTIMPL;
    if (!readGeometry(owner, metadata)) return E_FAIL;
    Apartment apartment;
    if (FAILED(apartment.status) && apartment.status != RPC_E_CHANGED_MODE) return apartment.status;
    try {
        if (!systemEffectsAllowed()) return E_NOTIMPL;
        Microsoft::WRL::ComPtr<IDesktopWallpaper> desktop;
        auto result = CoCreateInstance(__uuidof(DesktopWallpaper), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&desktop));
        if (FAILED(result)) return result;
        DESKTOP_WALLPAPER_POSITION mode{};
        COLORREF color{};
        if (FAILED(result = desktop->GetPosition(&mode)) ||
            FAILED(result = desktop->GetBackgroundColor(&color))) return result;

        wchar_t* wallpaper{};
        if (mode == DWPOS_SPAN) {
            result = desktop->GetWallpaper(nullptr, &wallpaper);
        } else {
            UINT count{};
            if (FAILED(result = desktop->GetMonitorDevicePathCount(&count))) return result;
            result = E_NOTIMPL;
            for (UINT i = 0; i < count; ++i) {
                wchar_t* rawId{};
                if (FAILED(desktop->GetMonitorDevicePathAt(i, &rawId))) continue;
                const std::unique_ptr<wchar_t, FreeComString> id(rawId);
                RECT bounds{};
                if (FAILED(desktop->GetMonitorRECT(id.get(), &bounds))) continue;
                if (bounds.left != metadata[4] || bounds.top != metadata[5] ||
                    bounds.right != metadata[6] || bounds.bottom != metadata[7]) continue;
                result = desktop->GetWallpaper(id.get(), &wallpaper);
                break;
            }
        }
        const std::unique_ptr<wchar_t, FreeComString> owned(wallpaper);
        if (result != S_OK || !isLocalWallpaper(owned.get())) return E_NOTIMPL;
        const auto chars = std::wcslen(owned.get());
        if (chars >= static_cast<size_t>(pathChars)) return HRESULT_FROM_WIN32(ERROR_INSUFFICIENT_BUFFER);
        std::wmemcpy(path, owned.get(), chars + 1);
        metadata[12] = static_cast<int32_t>(mode);
        metadata[13] = static_cast<int32_t>(color);
        return S_OK;
    } catch (...) {
        return winrt::to_hresult();
    }
}