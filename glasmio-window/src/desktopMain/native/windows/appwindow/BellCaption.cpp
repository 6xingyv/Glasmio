// SPDX-License-Identifier: Apache-2.0
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include "BellCaption.h"
#include <appmodel.h>
#include <MddBootstrap.h>
#include <winrt/base.h>
#include <winrt/Microsoft.UI.Interop.h>
#include <winrt/Microsoft.UI.Dispatching.h>
#include <winrt/Microsoft.UI.Input.h>
#include <winrt/Microsoft.UI.Windowing.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Graphics.h>
#include <winrt/Windows.UI.h>
#include <algorithm>
#include <array>
#include <mutex>
#include <string>
#include <vector>

using namespace winrt::Microsoft::UI::Dispatching;
using namespace winrt::Microsoft::UI::Windowing;
using namespace winrt::Microsoft::UI::Input;
using winrt::Windows::Graphics::RectInt32;

namespace {
constexpr size_t maxRects=128;
thread_local int32_t stage=BELL_NONE;
thread_local bool inside=false;
thread_local HWND active=nullptr;  // one Bell top-level window per window-owning thread
thread_local bool coInitialized=false;
thread_local DispatcherQueueController queue{nullptr};
thread_local AppWindow app{nullptr};
thread_local AppWindowTitleBar bar{nullptr};
thread_local InputNonClientPointerSource input{nullptr};
thread_local bool changed=false;
thread_local bool registered=false;
thread_local int buttonSurface=-1; // -1: inherited, 0: system palette, 1: transparent
thread_local int buttonGlyphPalette=-1; // -1: inherited, 0: light background, 1: dark background
thread_local BellCaptionLayout currentLayout{};
thread_local std::vector<RectInt32> currentDrag, currentPass;
thread_local winrt::Windows::Foundation::IAsyncAction draining{nullptr};
thread_local DWORD drainingOn=0;
struct Guard { Guard() noexcept {inside=true;} ~Guard() {inside=false;} };

HRESULT set(int32_t s, HRESULT hr) noexcept { stage=s; return hr; }
HRESULT onOwner(HWND hwnd) noexcept {
    DWORD pid{};
    const DWORD tid=GetWindowThreadProcessId(hwnd,&pid);
    if (!tid || pid!=GetCurrentProcessId() || GetAncestor(hwnd,GA_ROOT)!=hwnd)
        return set(BELL_OWNER,E_INVALIDARG);
    if (tid!=GetCurrentThreadId())
        return set(BELL_OWNER,RPC_E_WRONG_THREAD);
    if (inside) return set(BELL_REENTRANT,HRESULT_FROM_WIN32(ERROR_BUSY));
    return S_OK;
}
HRESULT whileActive(HWND hwnd) noexcept {
    const HRESULT hr=onOwner(hwnd);
    if (FAILED(hr)) return hr;
    if (active!=hwnd || !bar || !input) return set(BELL_NOT_ATTACHED,HRESULT_FROM_WIN32(ERROR_NOT_FOUND));
    return S_OK;
}

// Explicit A/B opt-in init. The official *app-local*, version-matched bootstrap DLL must
// be a sibling of this bridge. It locates the already-installed v1.8 framework (no installers).
// Keep the bootstrap package graph registered for JVM lifetime, even after detaching one HWND.
HRESULT bootstrap() {
    static std::mutex mutex;
    static HMODULE bootstrapModule{};
    static const wchar_t moduleMarker{};
    const std::lock_guard<std::mutex> guard(mutex);
    if (bootstrapModule) return S_OK;
    stage=BELL_BOOTSTRAP_PATH;
    HMODULE thisModule{};
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS|GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                           &moduleMarker,&thisModule))
        return HRESULT_FROM_WIN32(GetLastError());
    std::array<wchar_t,32768> path{};
    const DWORD n=GetModuleFileNameW(thisModule,path.data(),static_cast<DWORD>(path.size()));
    if (!n || n>=path.size()) return HRESULT_FROM_WIN32(n ? ERROR_INSUFFICIENT_BUFFER : GetLastError());
    std::wstring file(path.data(),n);
    const auto slash=file.find_last_of(L"\\/");
    if (slash==std::wstring::npos) return E_UNEXPECTED;
    file.resize(slash+1);
    file+=L"Microsoft.WindowsAppRuntime.Bootstrap.dll";
    stage=BELL_BOOTSTRAP_DLL;
    HMODULE candidate=LoadLibraryExW(file.c_str(),nullptr,LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR|LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!candidate) return HRESULT_FROM_WIN32(GetLastError());
    const auto init=reinterpret_cast<decltype(&MddBootstrapInitialize2)>(GetProcAddress(candidate,"MddBootstrapInitialize2"));
    if (!init) { FreeLibrary(candidate); return HRESULT_FROM_WIN32(ERROR_PROC_NOT_FOUND); }
    stage=BELL_BOOTSTRAP_RUNTIME;
    constexpr UINT version=0x00010008;
    const PACKAGE_VERSION minVersion{};
    const HRESULT hr=init(version,nullptr,minVersion,MddBootstrapInitializeOptions_None);
    if (FAILED(hr)) { FreeLibrary(candidate); return hr; }
    bootstrapModule=candidate;  // No installation; don't unload the app-local opt-in module during tests.
    return S_OK;
}

HRESULT readLayout(HWND hwnd,BellCaptionLayout& out) {
    stage=BELL_METRICS;
    RECT cr{};
    if (!GetClientRect(hwnd,&cr)) return HRESULT_FROM_WIN32(GetLastError());
    const auto dpi=GetDpiForWindow(hwnd);
    const int32_t left=bar.LeftInset(), right=bar.RightInset(), h=bar.Height();
    if (!dpi || left<0 || right<0 || h<=0) return E_UNEXPECTED;
    out={static_cast<int32_t>(dpi),left,right,h,int32_t(cr.right),int32_t(cr.bottom)};
    currentLayout=out;
    return S_OK;
}

void refreshButtonSurface() noexcept {
    HIGHCONTRASTW contrast{sizeof(HIGHCONTRASTW),0,nullptr};
    const bool transparent=SystemParametersInfoW(SPI_GETHIGHCONTRAST,sizeof(contrast),&contrast,0)
        && !(contrast.dwFlags&HCF_HIGHCONTRASTON);
    const int mode=transparent ? 1 : 0;
    if (buttonSurface==mode || (!transparent && buttonSurface<0)) return;
    using winrt::Windows::Foundation::IReference;
    using winrt::Windows::UI::Color;
    try {
        IReference<Color> color{nullptr}; // null restores the system contrast palette
        if (transparent) color=winrt::box_value(Color{0,0,0,0}).as<IReference<Color>>();
        // Only normal active/inactive fills. The SDK owns glyphs, hover, press and close red.
        bar.ButtonBackgroundColor(color);
        bar.ButtonInactiveBackgroundColor(color);
        buttonSurface=mode;
    } catch (...) {
        // Optional appearance must never disable a functioning native title bar.
        try { bar.ButtonBackgroundColor(IReference<Color>{nullptr}); } catch (...) {}
        try { bar.ButtonInactiveBackgroundColor(IReference<Color>{nullptr}); } catch (...) {}
        buttonSurface=-1;
    }
}

void refreshButtonGlyphs(int requested) noexcept {
    HIGHCONTRASTW contrast{sizeof(HIGHCONTRASTW),0,nullptr};
    const bool highContrast= !SystemParametersInfoW(SPI_GETHIGHCONTRAST,sizeof(contrast),&contrast,0)
        || (contrast.dwFlags&HCF_HIGHCONTRASTON);
    const int mode=highContrast ? -1 : requested;
    if (mode==buttonGlyphPalette) return;
    using winrt::Windows::Foundation::IReference;
    using winrt::Windows::UI::Color;
    const auto color=[](uint8_t v) { return winrt::box_value(Color{255,v,v,v}).as<IReference<Color>>(); };
    try {
        // Keep all system hover/pressed states, including the Close button overlay.
        bar.ButtonForegroundColor(mode<0 ? IReference<Color>{nullptr} : color(mode==1 ? 255 : 26));
        bar.ButtonInactiveForegroundColor(mode<0 ? IReference<Color>{nullptr} : color(mode==1 ? 189 : 102));
        buttonGlyphPalette=mode;
    } catch (...) {
        try { bar.ButtonForegroundColor(IReference<Color>{nullptr}); } catch (...) {}
        try { bar.ButtonInactiveForegroundColor(IReference<Color>{nullptr}); } catch (...) {}
        buttonGlyphPalette=-1;
    }
}

HRESULT rollback() noexcept {
    HRESULT first=S_OK;
    const auto remember=[&] { if (SUCCEEDED(first)) first=winrt::to_hresult(); };
    if (input && registered) {
        try { input.ClearRegionRects(NonClientRegionKind::Caption); } catch (...) { remember(); }
        try { input.ClearRegionRects(NonClientRegionKind::Passthrough); } catch (...) { remember(); }
    }
    if (changed && bar) {
        try { bar.ResetToDefault(); } catch (...) { remember(); }
        try { if (bar.ExtendsContentIntoTitleBar()) bar.ExtendsContentIntoTitleBar(false); } catch (...) { remember(); }
        try { if (bar.ExtendsContentIntoTitleBar() && SUCCEEDED(first)) first=E_UNEXPECTED; } catch (...) { remember(); }
    }
    registered=false;
    currentDrag.clear(); currentPass.clear(); currentLayout={};
    buttonSurface=-1;
    buttonGlyphPalette=-1;
    changed=false;
    input=nullptr; bar=nullptr; app=nullptr; active=nullptr;
    if (queue && !draining) {
        // May be called from WndProc. Do not synchronously pump a nested loop.
        // Poll on our owner thread instead of uninitializing COM in async callbacks.
        try {
            draining=queue.ShutdownQueueAsync();
            drainingOn=GetCurrentThreadId();
        } catch (...) { remember(); }
    } else if (!queue && coInitialized && !draining) {
        winrt::uninit_apartment(); coInitialized=false;
    }
    return first;
}

// Restrict caller's regions to the usable client caption area. System caption slots are never
// registered manually, including in RTL. Captions and passthrough holes must not overlap.
HRESULT rectsFor(const BellCaptionLayout& l, const RECT* src, uint32_t count,std::vector<RectInt32>& out) {
    if (count>maxRects || (count && !src)) return E_INVALIDARG;
    const int lo=std::min(l.leftPx,l.clientWidthPx);
    const int hi=std::max(lo,l.clientWidthPx-l.rightPx);
    const int bot=std::min(l.clientHeightPx,l.heightPx);
    out.reserve(count);
    for(uint32_t i=0;i<count;++i) {
        RECT r=src[i];
        if (r.right<=r.left || r.bottom<=r.top) return E_INVALIDARG;
        r.left=std::max(r.left,LONG(lo)); r.right=std::min(r.right,LONG(hi));
        r.top=std::max(r.top,0L); r.bottom=std::min(r.bottom,LONG(bot));
        if (r.right>r.left && r.bottom>r.top)
            out.push_back({int32_t(r.left),int32_t(r.top),int32_t(r.right-r.left),int32_t(r.bottom-r.top)});
    }
    return S_OK;
}
bool sameRects(const std::vector<RectInt32>& a,const std::vector<RectInt32>& b) {
    return a.size()==b.size() && std::equal(a.begin(),a.end(),b.begin(),[](const RectInt32& x,const RectInt32& y) {
        return x.X==y.X && x.Y==y.Y && x.Width==y.Width && x.Height==y.Height;
    });
}
bool overlaps(const RectInt32& a,const RectInt32& b) {
    return a.X<b.X+b.Width && b.X<a.X+a.Width && a.Y<b.Y+b.Height && b.Y<a.Y+a.Height;
}
}

extern "C" HRESULT WINAPI BellCaptionAttach(HWND hwnd,BellCaptionLayout* out) {
    if (!out) return set(BELL_METRICS,E_POINTER);
    *out={};
    const HRESULT ownerHr=onOwner(hwnd);
    if (FAILED(ownerHr)) return ownerHr;
    Guard guard;
    if (active || draining) return set(BELL_ALREADY_ATTACHED,HRESULT_FROM_WIN32(ERROR_BUSY));
    const auto style=GetWindowLongPtrW(hwnd,GWL_STYLE);
    if ((style&WS_CAPTION)!=WS_CAPTION || !(style&WS_SYSMENU))
        return set(BELL_FRAME_STYLE,E_INVALIDARG); // do not edit AWT window decoration styles
    try {
        stage=BELL_WINRT_APARTMENT;
        if (!coInitialized) {
            winrt::init_apartment(winrt::apartment_type::single_threaded);
            coInitialized=true;
        }
        winrt::check_hresult(bootstrap());
        stage=BELL_DISPATCHER_QUEUE;
        if (!DispatcherQueue::GetForCurrentThread()) queue=DispatcherQueueController::CreateOnCurrentThread();
        stage=BELL_WINDOW_ID;
        const auto id=winrt::Microsoft::UI::GetWindowIdFromWindow(hwnd);
        stage=BELL_APP_WINDOW;
        app=AppWindow::GetFromWindowId(id);
        if (!app) winrt::throw_hresult(E_FAIL);
        stage=BELL_CUSTOMIZATION;
        if (!AppWindowTitleBar::IsCustomizationSupported()) winrt::throw_hresult(E_NOTIMPL);
        stage=BELL_EXTEND;
        bar=app.TitleBar();
        if (!bar) winrt::throw_hresult(E_FAIL);
        if (bar.ExtendsContentIntoTitleBar()) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS));
        changed=true; // rollback even if set partially succeeds and then throws
        bar.ExtendsContentIntoTitleBar(true);
        if (!bar.ExtendsContentIntoTitleBar()) winrt::throw_hresult(E_FAIL);
        // Windows owns the taller caption buttons; layout still reports actual pixels.
        // A system that does not accept Tall retains the working standard caption.
        try { bar.PreferredHeightOption(TitleBarHeightOption::Tall); } catch (...) {}
        // Leave corner clipping to the compositor (including snap/maximize and compatibility).
        refreshButtonSurface();
        stage=BELL_POINTER_SOURCE;
        input=InputNonClientPointerSource::GetForWindowId(id);
        if (!input) winrt::throw_hresult(E_NOTIMPL);
        winrt::check_hresult(readLayout(hwnd,*out));
        active=hwnd;
        return set(BELL_NONE,S_OK);
    } catch (...) {
        const auto original=stage;
        const HRESULT hr=winrt::to_hresult();
        const HRESULT undo=rollback();
        return FAILED(undo) ? set(BELL_ROLLBACK,undo) : set(original,hr);
    }
}

extern "C" HRESULT WINAPI BellCaptionMetrics(HWND hwnd,BellCaptionLayout* out) {
    if (!out) return set(BELL_METRICS,E_POINTER);
    *out={};
    const HRESULT hr=whileActive(hwnd);
    if (FAILED(hr)) return hr;
    Guard guard;
    try { winrt::check_hresult(readLayout(hwnd,*out)); return set(BELL_NONE,S_OK); }
    catch (...) { return set(BELL_METRICS,winrt::to_hresult()); }
}

extern "C" HRESULT WINAPI BellCaptionUpdate(HWND hwnd,const RECT* drag,uint32_t nd,const RECT* pass,uint32_t np) {
    const HRESULT hr=whileActive(hwnd);
    if (FAILED(hr)) return hr;
    Guard guard;
    try {
        const auto& l=currentLayout;
        stage=BELL_REGIONS;
        std::vector<RectInt32> d,p;
        winrt::check_hresult(rectsFor(l,drag,nd,d)); winrt::check_hresult(rectsFor(l,pass,np,p));
        for (const auto& a:d) for (const auto& b:p) if (overlaps(a,b)) return E_INVALIDARG;
        // The last owner-thread layout snapshot is authoritative. Do not round-trip
        // through WinRT metrics per UI animation frame, nor reapply identical regions.
        if (!sameRects(d,currentDrag)) {
            registered=true;
            if (d.empty()) input.ClearRegionRects(NonClientRegionKind::Caption);
            else input.SetRegionRects(NonClientRegionKind::Caption,d);
            currentDrag.swap(d);
        }
        if (!sameRects(p,currentPass)) {
            registered=true;
            if (p.empty()) input.ClearRegionRects(NonClientRegionKind::Passthrough);
            else input.SetRegionRects(NonClientRegionKind::Passthrough,p);
            currentPass.swap(p);
        }
        return set(BELL_NONE,S_OK);
    } catch (...) {
        const auto original=stage;
        const HRESULT failure=winrt::to_hresult();
        const HRESULT undo=rollback();
        return FAILED(undo) ? set(BELL_ROLLBACK,undo) : set(original,failure);
    }
}

extern "C" HRESULT WINAPI BellCaptionDetach(HWND hwnd) {
    const HRESULT hr=onOwner(hwnd);
    if (FAILED(hr)) return hr;
    Guard guard;
    if (active && active!=hwnd) return set(BELL_NOT_ATTACHED,E_INVALIDARG);
    const HRESULT undo=rollback();
    return set(FAILED(undo) ? BELL_ROLLBACK : BELL_NONE,undo);
}
extern "C" int32_t WINAPI BellCaptionLastStage() { return stage; }

extern "C" HRESULT WINAPI BellCaptionPollShutdown() {
    if (!draining) return S_OK;
    if (drainingOn!=GetCurrentThreadId()) return RPC_E_WRONG_THREAD;
    if (inside) return set(BELL_REENTRANT,HRESULT_FROM_WIN32(ERROR_BUSY));
    Guard guard;
    try {
        if (draining.Status()==winrt::Windows::Foundation::AsyncStatus::Started) return S_FALSE;
        HRESULT result=S_OK;
        try { draining.GetResults(); } catch (...) { result=winrt::to_hresult(); }
        draining=nullptr;
        drainingOn=0;
        queue=nullptr;
        if(coInitialized) { winrt::uninit_apartment(); coInitialized=false; }
        return set(FAILED(result) ? BELL_SHUTDOWN : BELL_NONE,result);
    } catch (...) { return set(BELL_SHUTDOWN,winrt::to_hresult()); }
}

void BellCaptionRefreshAppearance(HWND hwnd, int captionAppearance) {
    if (FAILED(whileActive(hwnd))) return;
    Guard guard;
    refreshButtonSurface();
    refreshButtonGlyphs(captionAppearance);
}

// WM_NCDESTROY is already disposing the HWND. Do not ask the SDK to rebuild
// the title bar on that dying peer; release only this thread's state.
HRESULT BellCaptionReleaseDyingWindow(HWND hwnd) {
    if (active!=hwnd) return S_FALSE;
    if (inside) return HRESULT_FROM_WIN32(ERROR_BUSY);
    Guard guard;
    registered=false;
    changed=false;
    return rollback();
}

// The material shares the existing app-local WinAppSDK bootstrap policy.
HRESULT BellCaptionBootstrapForMaterial() noexcept {
    try { return bootstrap(); } catch (...) { return winrt::to_hresult(); }
}
