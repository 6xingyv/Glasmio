// SPDX-License-Identifier: Apache-2.0
// Win32 custom frame on a caller-owned HWND. No DWM-internal APIs or capture.
#include <dwmapi.h>
#include <windowsx.h>
#include <atomic>
#include <mutex>
#include <unordered_map>
#include "glasmio-caption-geometry.hpp"

namespace native_caption {
constexpr DWORD frameBits = WS_POPUP | WS_CAPTION | WS_THICKFRAME |
    WS_SYSMENU | WS_MINIMIZEBOX | WS_MAXIMIZEBOX;
constexpr DWORD exBits = WS_EX_NOREDIRECTIONBITMAP;

struct Frame;
LRESULT CALLBACK ownerProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
LRESULT CALLBACK contentProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
std::mutex mutex;
std::atomic<ULONG_PTR> frameSequence{0};
std::unordered_map<HWND, std::shared_ptr<Frame>> windows;

std::shared_ptr<Frame> lookup(HWND hwnd) {
    const std::lock_guard lock(mutex);
    const auto found = windows.find(hwnd);
    return found == windows.end() ? nullptr : found->second;
}
void forget(HWND hwnd) {
    const std::lock_guard lock(mutex);
    windows.erase(hwnd);
}
UINT dispatchMessage() {
    static const UINT message = RegisterWindowMessageW(L"Glasmio.NativeCaption.7ECE4761.1");
    return message;
}
bool putLong(HWND hwnd, int index, LONG_PTR value) {
    SetLastError(ERROR_SUCCESS);
    return SetWindowLongPtrW(hwnd, index, value) != 0 || GetLastError() == ERROR_SUCCESS;
}
bool isOwner(HWND hwnd, DWORD& thread) {
    DWORD pid = 0;
    thread = GetWindowThreadProcessId(hwnd, &pid);
    return thread && pid == GetCurrentProcessId() && GetAncestor(hwnd, GA_ROOT) == hwnd &&
        GetWindow(hwnd, GW_OWNER) == nullptr;
}
bool isContent(HWND hwnd, HWND owner, DWORD thread) {
    DWORD pid = 0;
    return hwnd != owner && GetWindowThreadProcessId(hwnd, &pid) == thread &&
        pid == GetCurrentProcessId() && GetAncestor(hwnd, GA_ROOT) == owner;
}

struct Frame {
    HWND owner, content;
    const ULONG_PTR sequence = ++frameSequence;
    bool resizable;
    WNDPROC ownerOld = nullptr, contentOld = nullptr;
    DWORD originalStyle = 0, appliedStyle = 0, originalEx = 0;
    bool installed = false, exApplied = false, styleApplied = false, extended = false;
    bool lastFrameMaximized = false;
    std::atomic<bool> closeRequested{false};
    std::atomic<bool> dark{false};
    BOOL previousDark = FALSE, darkApplied = FALSE, changedDark = FALSE;
    DWM_WINDOW_CORNER_PREFERENCE previousCorner = DWMWCP_DEFAULT;
    bool changedCorner = false;

    Frame(HWND owner, HWND content, bool resize, bool theme) :
        owner(owner), content(content), resizable(resize), dark(theme) {}

    UINT dpi() const {
        const UINT value = GetDpiForWindow(owner);
        return value ? value : USER_DEFAULT_SCREEN_DPI;
    }
    int metric(int index) const { return GetSystemMetricsForDpi(index, dpi()); }
    int borderX() const { return metric(SM_CXSIZEFRAME) + metric(SM_CXPADDEDBORDER); }
    int borderY() const { return metric(SM_CYSIZEFRAME) + metric(SM_CXPADDEDBORDER); }
    int defaultCaptionHeight() const { return metric(SM_CYCAPTION) + borderY(); }

    void refreshFrame() {
        SetWindowPos(owner, nullptr, 0, 0, 0, 0,
            SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
    }
    HRESULT extend() {
        // Keep a real one-pixel top non-client strip while extending the
        // system caption over the clear application title row beneath it.
        MARGINS margin{0, 0, defaultCaptionHeight(), 0};
        return DwmExtendFrameIntoClientArea(owner, &margin);
    }
    void updateTheme() {
        const BOOL desired = dark ? TRUE : FALSE;
        if (DwmSetWindowAttribute(owner, DWMWA_USE_IMMERSIVE_DARK_MODE, &desired, sizeof(desired)) >= 0) {
            darkApplied = desired;
            changedDark = TRUE;
        }
    }
    HRESULT install() {
        if (closeRequested) return E_ABORT;
        originalEx = static_cast<DWORD>(GetWindowLongPtrW(owner, GWL_EXSTYLE));
        if (originalEx & WS_EX_LAYERED) return HRESULT_FROM_WIN32(ERROR_NOT_SUPPORTED);
        originalStyle = static_cast<DWORD>(GetWindowLongPtrW(owner, GWL_STYLE));
        if ((originalStyle & WS_CAPTION) == WS_CAPTION) return HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS);
        appliedStyle = (originalStyle & ~frameBits) | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX |
            (resizable ? WS_THICKFRAME | WS_MAXIMIZEBOX : 0);
        contentOld = reinterpret_cast<WNDPROC>(GetWindowLongPtrW(content, GWLP_WNDPROC));
        if (!contentOld) return E_FAIL;
        {
            const std::lock_guard lock(mutex);
            // owner and content use the same native UI thread.
            if (windows.count(content)) return HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS);
            windows.emplace(content, windows.at(owner));
        }
        if (!putLong(content, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(contentProc))) {
            forget(content);
            return E_FAIL;
        }
        exApplied = putLong(owner, GWL_EXSTYLE, static_cast<LONG_PTR>(originalEx | exBits));
        styleApplied = putLong(owner, GWL_STYLE, static_cast<LONG_PTR>(appliedStyle));
        if (!exApplied || !styleApplied) return E_FAIL;
        // Only these customizations of the reserved main window's frame
        // are owned by this helper. Capture their original values if readable.
        DwmGetWindowAttribute(owner, DWMWA_USE_IMMERSIVE_DARK_MODE, &previousDark, sizeof(previousDark));
        DwmGetWindowAttribute(owner, DWMWA_WINDOW_CORNER_PREFERENCE, &previousCorner, sizeof(previousCorner));
        const auto rounding = DWMWCP_ROUND;
        changedCorner = DwmSetWindowAttribute(owner, DWMWA_WINDOW_CORNER_PREFERENCE, &rounding, sizeof(rounding)) >= 0;
        updateTheme();
        lastFrameMaximized = IsZoomed(owner) != FALSE;
        installed = true;
        const auto hr = extend();
        extended = SUCCEEDED(hr);
        if (!extended) return hr;
        refreshFrame();
        return S_OK;
    }
    void restoreWindowData() {
        installed = false;
        if (extended) {
            MARGINS clear{};
            DwmExtendFrameIntoClientArea(owner, &clear);
            extended = false;
        }
        if (changedDark) {
            BOOL actual = darkApplied;
            DwmGetWindowAttribute(owner, DWMWA_USE_IMMERSIVE_DARK_MODE, &actual, sizeof(actual));
            if (actual == darkApplied)
                DwmSetWindowAttribute(owner, DWMWA_USE_IMMERSIVE_DARK_MODE, &previousDark, sizeof(previousDark));
            changedDark = FALSE;
        }
        if (changedCorner) {
            auto actual = DWMWCP_ROUND;
            DwmGetWindowAttribute(owner, DWMWA_WINDOW_CORNER_PREFERENCE, &actual, sizeof(actual));
            if (actual == DWMWCP_ROUND)
                DwmSetWindowAttribute(owner, DWMWA_WINDOW_CORNER_PREFERENCE, &previousCorner, sizeof(previousCorner));
            changedCorner = false;
        }
        if (styleApplied) {
            const auto current = static_cast<DWORD>(GetWindowLongPtrW(owner, GWL_STYLE));
            if ((current & frameBits) == (appliedStyle & frameBits))
                putLong(owner, GWL_STYLE, static_cast<LONG_PTR>((current & ~frameBits) | (originalStyle & frameBits)));
        }
        if (exApplied && !(originalEx & exBits)) {
            const auto current = static_cast<DWORD>(GetWindowLongPtrW(owner, GWL_EXSTYLE));
            putLong(owner, GWL_EXSTYLE, static_cast<LONG_PTR>(current & ~exBits));
        }
        if (styleApplied || exApplied) refreshFrame();
        styleApplied = exApplied = false;
    }
    bool restoreProc(HWND hwnd, WNDPROC ours, WNDPROC before) {
        if (!before || !IsWindow(hwnd)) return true;
        // Don't break a later subclass's chain. Keep this inactive trampoline
        // reachable until WM_NCDESTROY if another owner has layered onto it.
        if (GetWindowLongPtrW(hwnd, GWLP_WNDPROC) != reinterpret_cast<LONG_PTR>(ours)) return false;
        return putLong(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(before));
    }
    void uninstall() {
        restoreWindowData();
        if (lookup(content).get() == this && restoreProc(content, contentProc, contentOld)) forget(content);
        if (restoreProc(owner, ownerProc, ownerOld)) forget(owner);
    }

    bool captionBounds(RECT& rect, RECT window) const {
        if (!IsWindowVisible(owner) || IsIconic(owner)) return false;
        if (DwmGetWindowAttribute(owner, DWMWA_CAPTION_BUTTON_BOUNDS, &rect, sizeof(rect)) < 0)
            return false;
        const int width = window.right - window.left, height = window.bottom - window.top;
        if (rect.right <= rect.left || rect.bottom <= rect.top || rect.left < 0 ||
            rect.right > width || rect.top < 0 || rect.bottom > height ||
            rect.bottom > defaultCaptionHeight() + borderY()) return false;
        OffsetRect(&rect, window.left, window.top);
        return true;
    }

    LRESULT hitTest(LPARAM lp) const {
        LRESULT systemHit = HTNOWHERE;
        if (DwmDefWindowProc(owner, WM_NCHITTEST, 0, lp, &systemHit) &&
            systemHit != HTNOWHERE && systemHit != HTCLIENT)
            return systemHit; // Includes real HTMAXBUTTON, not a painted imitation.
        RECT bounds{};
        if (!GetWindowRect(owner, &bounds)) return HTCLIENT;
        const POINT p{GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
        if (!PtInRect(&bounds, p)) return HTNOWHERE;
        RECT buttons{};
        const bool measured = captionBounds(buttons, bounds);
        if (measured && PtInRect(&buttons, p))
            return HTCLIENT; // Never turn system-button space into a drag area.
        if (resizable && !IsZoomed(owner)) {
            const bool top = p.y < bounds.top + borderY(), bottom = p.y >= bounds.bottom - borderY();
            const bool left = p.x < bounds.left + borderX(), right = p.x >= bounds.right - borderX();
            if (top) return left ? HTTOPLEFT : right ? HTTOPRIGHT : HTTOP;
            if (bottom) return left ? HTBOTTOMLEFT : right ? HTBOTTOMRIGHT : HTBOTTOM;
            if (left || right) return left ? HTLEFT : HTRIGHT;
        }
        const LONG captionBottom = measured ? buttons.bottom : bounds.top + defaultCaptionHeight();
        return p.y < captionBottom ? HTCAPTION : HTCLIENT;
    }

    // Always run on the native window thread (its effective DPI context), so all
    // rectangles use matching coordinates even across monitors with negative origins.
    HRESULT snapshot(int* values) const {
        if (!installed) return E_FAIL;
        RECT window{}, buttons{}, client{};
        if (!GetWindowRect(owner, &window) || !GetClientRect(content, &client)) return E_FAIL;
        if (!captionBounds(buttons, window) || client.right <= 0 || client.bottom <= 0) return S_FALSE;
        RECT contentScreen = client;
        MapWindowPoints(content, HWND_DESKTOP, reinterpret_cast<POINT*>(&contentScreen), 2);
        values[0] = static_cast<int>(dpi());
        values[1] = buttons.left - contentScreen.left;
        values[2] = buttons.top - contentScreen.top;
        values[3] = buttons.right - contentScreen.left;
        values[4] = buttons.bottom - contentScreen.top;
        values[5] = contentScreen.right - contentScreen.left;
        values[6] = contentScreen.bottom - contentScreen.top;
        values[7] = IsZoomed(owner) ? 1 : 0;
        // Confirm DWM hit-tests native caption affordances. An accepted style or
        // valid RECT alone is not evidence that the original controls took over.
        unsigned controls = 0;
        const LONG y = buttons.top + (buttons.bottom - buttons.top) / 2;
        for (int i = 0; i != 12; ++i) {
            const LONG x = buttons.left + (buttons.right - buttons.left) * (2 * i + 1) / 24;
            LRESULT hit = HTNOWHERE;
            // WM_NCHITTEST uses signed 16-bit screen coordinates.
            if (x < -32768 || x > 32767 || y < -32768 || y > 32767) return S_FALSE;
            if (DwmDefWindowProc(owner, WM_NCHITTEST, 0, MAKELPARAM(x, y), &hit)) {
                if (hit == HTCLOSE) controls |= 1;
                if (hit == HTMINBUTTON) controls |= 2;
                if (hit == HTMAXBUTTON) controls |= 4;
            }
        }
        return (controls & (resizable ? 7U : 3U)) == (resizable ? 7U : 3U) ? S_OK : S_FALSE;
    }
};

enum Request { Open = 1, Close, Theme, Snapshot };
struct Exchange {
    // Writes stay owned by the native thread even if the caller timed out.
    std::mutex snapshotLock;
    std::array<int, 8> snapshot{};
    HRESULT status = E_FAIL;
};
std::mutex exchangesMutex;
std::unordered_map<HWND, std::shared_ptr<Exchange>> exchanges;
std::shared_ptr<Exchange> findExchange(HWND hwnd) {
    const std::lock_guard lock(exchangesMutex);
    const auto found = exchanges.find(hwnd);
    return found == exchanges.end() ? nullptr : found->second;
}
void detachExchange(HWND hwnd, Exchange* request) {
    const std::lock_guard lock(exchangesMutex);
    const auto found = exchanges.find(hwnd);
    if (found != exchanges.end() && found->second.get() == request) exchanges.erase(found);
}
HRESULT send(const Frame& frame, Request request) {
    // The supplied HWND is verified to be owned by this same process and
    // Only its generation number is passed through this registered message.
    DWORD_PTR result = 0;
    if (!SendMessageTimeoutW(frame.owner, dispatchMessage(), request, static_cast<LPARAM>(frame.sequence),
            SMTO_BLOCK | SMTO_ABORTIFHUNG | SMTO_ERRORONEXIT, 750, &result))
        return HRESULT_FROM_WIN32(ERROR_TIMEOUT);
    return static_cast<HRESULT>(result);
}

LRESULT CALLBACK ownerProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    const auto f = lookup(hwnd);
    if (!f) return DefWindowProcW(hwnd, msg, wp, lp);
    if (msg == dispatchMessage()) {
        if (static_cast<ULONG_PTR>(lp) != f->sequence) return E_ABORT;
        switch (wp) {
            case Open: {
                const HRESULT hr = guarded([&] { winrt::check_hresult(f->install()); });
                if (FAILED(hr)) f->uninstall();
                return hr;
            }
            case Close: f->uninstall(); return S_OK;
            case Theme: if (f->installed) f->updateTheme(); return S_OK;
            case Snapshot: {
                if (const auto request = findExchange(hwnd)) {
                    const std::lock_guard lock(request->snapshotLock);
                    request->status = f->snapshot(request->snapshot.data());
                }
                return S_OK;
            }
            default: return E_INVALIDARG;
        }
    }
    const auto callOriginal = [&] { return CallWindowProcW(f->ownerOld, hwnd, msg, wp, lp); };
    if (msg == WM_NCDESTROY) {
        f->installed = false;
        if (lookup(f->content).get() == f.get() && f->restoreProc(f->content, contentProc, f->contentOld)) forget(f->content);
        const auto result = callOriginal();
        forget(hwnd);
        return result;
    }
    if (!f->installed) return callOriginal();
    switch (msg) {
        case WM_NCCALCSIZE: {
            if (!lp || IsIconic(hwnd)) break;
            // Use the Win32 non-client side/bottom and maximized geometry,
            // rather than AWT's "undecorated" insets based on Java flags.
            auto& r = wp ? reinterpret_cast<NCCALCSIZE_PARAMS*>(lp)->rgrc[0] : *reinterpret_cast<RECT*>(lp);
            const RECT proposed = r;
            const LRESULT result = DefWindowProcW(hwnd, msg, wp, lp);
            const bool maximized = IsZoomed(hwnd) != FALSE;
            MONITORINFO info{};
            info.cbSize = sizeof(info);
            const RECT* work = nullptr;
            if (maximized) {
                const HMONITOR monitor = MonitorFromRect(&proposed, MONITOR_DEFAULTTONULL);
                if (monitor && GetMonitorInfoW(monitor, &info)) work = &info.rcWork;
            }
            r = clientRectWithinFrame(proposed, r, maximized, maximized ? f->borderY() : 0, work);
            return wp ? 0 : result;
        }
        case WM_NCHITTEST: return f->hitTest(lp);
        case WM_NCMOUSEMOVE: case WM_NCMOUSELEAVE:
        case WM_NCLBUTTONDOWN: case WM_NCLBUTTONUP: case WM_NCLBUTTONDBLCLK: {
            LRESULT result = 0;
            if (DwmDefWindowProc(hwnd, msg, wp, lp, &result)) return result;
            break;
        }
        case WM_SIZE: {
            const auto result = callOriginal();
            // Minimize preserves the underlying placement. Re-extend once
            // when maximize/restore actually changes, without resizing the
            // HWND or asking Win32 to recalculate the outer frame again.
            if (f->installed && IsWindow(hwnd) && (wp == SIZE_MAXIMIZED || wp == SIZE_RESTORED)) {
                const bool maximized = IsZoomed(hwnd) != FALSE;
                if (f->lastFrameMaximized != maximized) {
                    f->lastFrameMaximized = maximized;
                    f->extend();
                }
            }
            return result;
        }
        case WM_ACTIVATE: case WM_DPICHANGED: case WM_DWMCOMPOSITIONCHANGED: {
            const auto result = callOriginal();
            if (IsWindow(hwnd)) f->extend();
            return result;
        }
        default: break;
    }
    return callOriginal();
}

LRESULT CALLBACK contentProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    const auto f = lookup(hwnd);
    if (!f) return DefWindowProcW(hwnd, msg, wp, lp);
    if (msg == WM_NCHITTEST && f->installed) {
        const auto hit = f->hitTest(lp);
        // The Skiko canvas and frame have the same Windows UI thread. Let
        // Win32's normal parent hit-test handle non-client gestures.
        if (hit != HTCLIENT && hit != HTNOWHERE) return HTTRANSPARENT;
    }
    const auto result = CallWindowProcW(f->contentOld, hwnd, msg, wp, lp);
    if (msg == WM_NCDESTROY) forget(hwnd);
    return result;
}
} // namespace native_caption

extern "C" __declspec(dllexport) unsigned WINAPI glasmio_native_caption_abi() noexcept { return 1; }

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_native_caption_open(
    HWND owner, HWND content, BOOL resizable, BOOL dark, void** output) noexcept {
    using namespace native_caption;
    if (!output) return E_POINTER;
    *output = nullptr;
    return guarded([&] {
        DWORD thread = 0;
        if (!isOwner(owner, thread) || !isContent(content, owner, thread) || !dispatchMessage())
            winrt::throw_hresult(E_INVALIDARG);
        auto frame = std::make_shared<Frame>(owner, content, resizable != 0, dark != 0);
        auto token = std::make_unique<std::shared_ptr<Frame>>(frame);
        frame->ownerOld = reinterpret_cast<WNDPROC>(GetWindowLongPtrW(owner, GWLP_WNDPROC));
        if (!frame->ownerOld) winrt::throw_hresult(E_FAIL);
        {
            const std::lock_guard lock(mutex);
            if (!windows.emplace(owner, frame).second) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS));
        }
        if (!putLong(owner, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(ownerProc))) {
            forget(owner);
            winrt::throw_hresult(E_FAIL);
        }
        const auto hr = send(*frame, Open);
        if (FAILED(hr)) {
            frame->closeRequested = true;
            PostMessageW(owner, dispatchMessage(), Close, static_cast<LPARAM>(frame->sequence));
            winrt::throw_hresult(hr);
        }
        *output = token.release();
    });
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_native_caption_snapshot(
    void* handle, int* values, unsigned count) noexcept {
    using namespace native_caption;
    if (!handle || !values || count != 8) return E_INVALIDARG;
    auto& frame = **static_cast<std::shared_ptr<Frame>*>(handle);
    if (lookup(frame.owner).get() != &frame) return E_FAIL;
    HRESULT result = E_FAIL;
    const auto hr = guarded([&] {
        auto request = std::make_shared<Exchange>();
        {
            const std::lock_guard lock(exchangesMutex);
            if (!exchanges.emplace(frame.owner, request).second) winrt::throw_hresult(E_PENDING);
        }
        result = send(frame, Snapshot);
        detachExchange(frame.owner, request.get());
        if (SUCCEEDED(result)) {
            const std::lock_guard lock(request->snapshotLock);
            result = request->status;
            if (result == S_OK) std::copy(request->snapshot.begin(), request->snapshot.end(), values);
        }
    });
    return FAILED(hr) ? hr : result;
}

extern "C" __declspec(dllexport) void WINAPI glasmio_native_caption_update(void* handle, BOOL dark) noexcept {
    using namespace native_caption;
    if (!handle) return;
    auto& frame = **static_cast<std::shared_ptr<Frame>*>(handle);
    if (lookup(frame.owner).get() != &frame) return;
    frame.dark = dark != 0;
    PostMessageW(frame.owner, dispatchMessage(), Theme, static_cast<LPARAM>(frame.sequence));
}

extern "C" __declspec(dllexport) void WINAPI glasmio_native_caption_close(void* handle) noexcept {
    using namespace native_caption;
    if (!handle) return;
    const std::unique_ptr<std::shared_ptr<Frame>> token(static_cast<std::shared_ptr<Frame>*>(handle));
    auto& frame = **token;
    if (lookup(frame.owner).get() != &frame) return;
    frame.closeRequested = true;
    if (FAILED(send(frame, Close))) PostMessageW(frame.owner, dispatchMessage(), Close, static_cast<LPARAM>(frame.sequence));
}
