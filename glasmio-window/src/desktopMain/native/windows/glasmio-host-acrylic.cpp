// SPDX-License-Identifier: Apache-2.0
// App-owned HostBackdrop; no capture or access to Skiko or system textures.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <unknwn.h>
#include <d2d1_1.h>
#include <d2d1effects.h>
#include <dispatcherqueue.h>
#include <windows.ui.composition.interop.h>
#include <windows.graphics.effects.interop.h>
#include <winrt/Windows.UI.Composition.h>
#include <winrt/Windows.UI.Composition.Desktop.h>
#include <winrt/Windows.Graphics.Effects.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.System.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <future>
#include <memory>
#include <vector>
namespace comp = winrt::Windows::UI::Composition;
namespace fx = winrt::Windows::Graphics::Effects;
namespace foundation = winrt::Windows::Foundation;
namespace systemrt = winrt::Windows::System;
namespace abi = ABI::Windows::Graphics::Effects;
namespace desktopabi = ABI::Windows::UI::Composition::Desktop;
namespace {
struct Effect : winrt::implements<Effect, fx::IGraphicsEffect,
        fx::IGraphicsEffectSource, abi::IGraphicsEffectD2D1Interop> {
    Effect(GUID type, std::vector<fx::IGraphicsEffectSource> sources,
           std::vector<foundation::IInspectable> properties)
        : type_(type), sources_(std::move(sources)), properties_(std::move(properties)) {}
    winrt::hstring Name() const { return name_; }
    void Name(winrt::hstring const& name) { name_ = name; }

    HRESULT __stdcall GetEffectId(GUID* result) noexcept override {
        *result = type_;
        return S_OK;
    }
    HRESULT __stdcall GetNamedPropertyMapping(LPCWSTR, UINT*, abi::GRAPHICS_EFFECT_PROPERTY_MAPPING*) noexcept override {
        return E_INVALIDARG; // Static test effects; no animatable properties.
    }
    HRESULT __stdcall GetPropertyCount(UINT* result) noexcept override {
        *result = static_cast<UINT>(properties_.size());
        return S_OK;
    }
    HRESULT __stdcall GetProperty(UINT index, ABI::Windows::Foundation::IPropertyValue** result) noexcept override {
        *result = nullptr;
        if (index >= properties_.size()) return E_INVALIDARG;
        return reinterpret_cast<::IUnknown*>(winrt::get_abi(properties_[index]))->QueryInterface(IID_PPV_ARGS(result));
    }
    HRESULT __stdcall GetSourceCount(UINT* result) noexcept override {
        *result = static_cast<UINT>(sources_.size());
        return S_OK;
    }
    HRESULT __stdcall GetSource(UINT index, abi::IGraphicsEffectSource** result) noexcept override {
        *result = nullptr;
        if (index >= sources_.size()) return E_INVALIDARG;
        auto* source = reinterpret_cast<abi::IGraphicsEffectSource*>(winrt::get_abi(sources_[index]));
        source->AddRef();
        *result = source;
        return S_OK;
    }

private:
    GUID type_;
    std::vector<fx::IGraphicsEffectSource> sources_;
    std::vector<foundation::IInspectable> properties_;
    winrt::hstring name_;
};

class Apartment {
public:
    Apartment() {
        const HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        if (hr != RPC_E_CHANGED_MODE) winrt::check_hresult(hr);
        uninitialize_ = SUCCEEDED(hr);
    }
    ~Apartment() { if (uninitialize_) CoUninitialize(); }
    Apartment(Apartment const&) = delete;
    Apartment& operator=(Apartment const&) = delete;
private:
    bool uninitialize_ = false;
};

template<class F>
HRESULT guarded(F action) noexcept {
    try { action(); return S_OK; }
    catch (winrt::hresult_error const& e) { return static_cast<HRESULT>(e.code().value); }
    catch (std::bad_alloc const&) { return E_OUTOFMEMORY; }
    catch (...) { return E_FAIL; }
}

struct Surface {
    HWND owner, content;
    comp::Compositor compositor{nullptr};
    comp::Desktop::DesktopWindowTarget target{nullptr};
    comp::SpriteVisual plane{nullptr};
    bool dark = false;
    unsigned dpi = 0;

    Surface(HWND window, HWND child) : owner(window), content(child) {}
    bool ownsPeer() const noexcept {
        DWORD pid = 0;
        return owner != content && IsWindow(owner) && IsWindow(content) &&
               GetWindowThreadProcessId(content, &pid) != 0 && pid == GetCurrentProcessId() &&
               GetAncestor(content, GA_ROOT) == owner;
    }

    comp::CompositionEffectBrush makeBrush(bool darkMode, unsigned pixelsPerInch) {
        using PV = foundation::PropertyValue;
        const float sigma = 11.f * float(pixelsPerInch) / 96.f;
        const std::array<float, 4> tint = darkMode ?
            std::array{0.10f, 0.12f, 0.16f, 0.45f} : std::array{0.94f, 0.95f, 0.97f, 0.45f};
        const comp::CompositionEffectSourceParameter backdrop{L"Host"};
        auto blurred = winrt::make<Effect>(CLSID_D2D1GaussianBlur,
            std::vector{backdrop.as<fx::IGraphicsEffectSource>()},
            std::vector{PV::CreateSingle(sigma), PV::CreateUInt32(D2D1_GAUSSIANBLUR_OPTIMIZATION_BALANCED),
                        PV::CreateUInt32(D2D1_BORDER_MODE_HARD)});
        auto colored = winrt::make<Effect>(CLSID_D2D1Flood, std::vector<fx::IGraphicsEffectSource>{},
            std::vector{PV::CreateSingleArray(tint)});
        auto mix = winrt::make<Effect>(CLSID_D2D1Composite,
            std::vector{blurred.as<fx::IGraphicsEffectSource>(), colored.as<fx::IGraphicsEffectSource>()},
            std::vector{PV::CreateUInt32(D2D1_COMPOSITE_MODE_SOURCE_OVER)});
        auto factory = compositor.CreateEffectFactory(mix);
        winrt::check_hresult(factory.ExtendedError());
        auto brush = factory.CreateBrush();
        brush.SetSourceParameter(L"Host", compositor.CreateHostBackdropBrush());
        return brush;
    }

    void update(bool darkMode) {
        if (!ownsPeer()) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE));
        RECT client{};
        if (!GetClientRect(content, &client)) winrt::throw_last_error();
        plane.Size({float(client.right), float(client.bottom)});
        const UINT monitorDpi = GetDpiForWindow(content);
        const unsigned nextDpi = std::clamp(monitorDpi ? monitorDpi : 96U, 48U, 768U);
        if (dpi == nextDpi && dark == darkMode) return;
        plane.Brush(makeBrush(darkMode, nextDpi));
        dark = darkMode;
        dpi = nextDpi;
    }

    void open(bool darkMode) {
        if (!ownsPeer()) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE));
        compositor = comp::Compositor();
        plane = compositor.CreateSpriteVisual();
        update(darkMode);
        using TargetAbi = desktopabi::IDesktopWindowTarget;
        // Same owned content HWND, separate lower target. Skiko retains the
        // top composition target and its own renderer/alpha swap chain.
        winrt::check_hresult(compositor.as<desktopabi::ICompositorDesktopInterop>()->CreateDesktopWindowTarget(
            content, FALSE, reinterpret_cast<TargetAbi**>(winrt::put_abi(target))));
        target.Root(plane);
    }

    void close() noexcept {
        if (target) {
            try { target.Root(nullptr); } catch (...) {}
        }
        target = nullptr;
        plane = nullptr;
        compositor = nullptr;
    }
};

template<class F>
HRESULT onQueue(systemrt::DispatcherQueue const& queue, F action) noexcept {
    try {
        auto completion = std::make_shared<std::promise<HRESULT>>();
        auto result = completion->get_future();
        if (!queue.TryEnqueue([completion, action]() noexcept {
            completion->set_value(guarded(action));
        })) return HRESULT_FROM_WIN32(ERROR_OPERATION_ABORTED);
        if (result.wait_for(std::chrono::milliseconds(1500)) != std::future_status::ready) {
            return HRESULT_FROM_WIN32(ERROR_TIMEOUT);
        }
        return result.get();
    } catch (...) { return E_FAIL; }
}

struct Session {
    systemrt::DispatcherQueueController controller{nullptr};
    std::shared_ptr<Surface> surface;

    systemrt::DispatcherQueue queue() const { return controller.DispatcherQueue(); }

    void close() noexcept {
        if (!controller) return;
        auto s = surface;
        try {
            if (s) onQueue(queue(), [s] { s->close(); });
            controller.ShutdownQueueAsync();
        } catch (...) {}
        surface.reset();
        controller = nullptr;
    }
    ~Session() { close(); }
};
} // namespace

extern "C" __declspec(dllexport) unsigned WINAPI glasmio_host_acrylic_abi() noexcept { return 1; }

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_host_acrylic_open(
    HWND owner, HWND content, BOOL dark, void** output) noexcept {
    if (!output || !owner || !content) return E_INVALIDARG;
    *output = nullptr;
    return guarded([&] {
        Apartment apartment;
        auto result = std::make_unique<Session>();
        auto surface = std::make_shared<Surface>(owner, content);
        if (!surface->ownsPeer()) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE));
        result->surface = surface;
        DispatcherQueueOptions options{sizeof(DispatcherQueueOptions), DQTYPE_THREAD_DEDICATED, DQTAT_COM_STA};
        winrt::check_hresult(CreateDispatcherQueueController(options,
            reinterpret_cast<ABI::Windows::System::IDispatcherQueueController**>(winrt::put_abi(result->controller))));
        winrt::check_hresult(onQueue(result->queue(), [surface, dark] { surface->open(dark != 0); }));
        *output = result.release();
    });
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_host_acrylic_update(
    void* handle, BOOL dark) noexcept {
    if (!handle) return E_INVALIDARG;
    return guarded([&] {
        Apartment apartment;
        auto* session = static_cast<Session*>(handle);
        auto s = session->surface;
        winrt::check_hresult(onQueue(session->queue(), [s, dark] { s->update(dark != 0); }));
    });
}

extern "C" __declspec(dllexport) void WINAPI glasmio_host_acrylic_close(void* handle) noexcept {
    if (!handle) return;
    std::unique_ptr<Session> session(static_cast<Session*>(handle));
    guarded([&] {
        Apartment apartment;
        session->close();
    });
}

#include "glasmio-native-caption.hpp"
