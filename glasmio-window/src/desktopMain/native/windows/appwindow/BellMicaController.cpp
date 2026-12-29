// SPDX-License-Identifier: Apache-2.0
// System-owned Mica on our existing Skiko child HWND. No desktop capture.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <dispatcherqueue.h>
#include <windows.ui.composition.interop.h>
#include <winrt/Windows.UI.Composition.h>
#include <winrt/Windows.UI.Composition.Desktop.h>
#include <winrt/Windows.System.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Microsoft.UI.Interop.h>
#include <winrt/Microsoft.UI.Composition.SystemBackdrops.h>
#include <atomic>
#include <chrono>
#include <future>
#include <memory>
#include <utility>

HRESULT BellCaptionBootstrapForMaterial() noexcept;

namespace {
namespace comp = winrt::Windows::UI::Composition;
namespace systemrt = winrt::Windows::System;
namespace backdrop = winrt::Microsoft::UI::Composition::SystemBackdrops;
namespace dcompabi = ABI::Windows::UI::Composition::Desktop;
enum Stage : int32_t { None, Ownership, Runtime, Queue, Support, Compositor, Target, WindowId, Controller, Attach, Configuration };
struct Apartment {
    HRESULT status = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    Apartment() { if (FAILED(status) && status != RPC_E_CHANGED_MODE) winrt::throw_hresult(status); }
    ~Apartment() { if (SUCCEEDED(status)) CoUninitialize(); }
};

bool owns(HWND owner, HWND child) noexcept {
    DWORD ownerPid{}, childPid{};
    return owner && child && owner != child &&
           GetWindowThreadProcessId(owner, &ownerPid) && GetWindowThreadProcessId(child, &childPid) &&
           ownerPid == GetCurrentProcessId() && childPid == ownerPid &&
           GetAncestor(owner, GA_ROOT) == owner && GetAncestor(child, GA_ROOT) == owner;
}

struct Material final : std::enable_shared_from_this<Material> {
    const HWND owner, child;
    comp::Compositor compositor{nullptr};
    comp::Desktop::DesktopWindowTarget target{nullptr};
    backdrop::MicaController material{nullptr};
    backdrop::SystemBackdropConfiguration configuration{nullptr};
    backdrop::ISystemBackdropControllerWithTargets::StateChanged_revoker onState;
    std::atomic<int32_t> stage{Ownership};
    std::atomic<int32_t> state{-1};

    Material(HWND owner, HWND child) noexcept : owner(owner), child(child) {}

    void open(bool dark, bool active) {
        if (!owns(owner, child)) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE));

        stage = Support;
        if (!backdrop::MicaController::IsSupported()) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_NOT_SUPPORTED));
        stage = Compositor;
        compositor = comp::Compositor();
        stage = Target;
        // Same child HWND as Skiko's confirmed PREMULTIPLIED *top* target.
        // Bind above the child's HDC, below the exact existing Skiko visual;
        // the owner and its AppWindow-owned caption visuals stay untouched.
        auto interop = compositor.as<dcompabi::ICompositorDesktopInterop>();
        winrt::check_hresult(interop->CreateDesktopWindowTarget(
            child, FALSE, reinterpret_cast<dcompabi::IDesktopWindowTarget**>(winrt::put_abi(target))));
        target.Root(compositor.CreateContainerVisual());
        stage = WindowId;
        const auto id = winrt::Microsoft::UI::GetWindowIdFromWindow(child);
        stage = Controller;
        material = backdrop::MicaController();
        material.Kind(backdrop::MicaKind::Base);
        configuration = backdrop::SystemBackdropConfiguration();
        configuration.Theme(dark ? backdrop::SystemBackdropTheme::Dark : backdrop::SystemBackdropTheme::Light);
        configuration.IsInputActive(active);
        stage = Attach;
        if (!material.SetTarget(id, target)) winrt::throw_hresult(HRESULT_FROM_WIN32(ERROR_NOT_SUPPORTED));
        stage = Configuration;
        material.SetSystemBackdropConfiguration(configuration);
        auto weak = weak_from_this();
        onState = material.StateChanged(winrt::auto_revoke, [weak](auto const& sender, auto const&) {
            if (auto self = weak.lock()) {
                try { self->state = static_cast<int32_t>(sender.State()); } catch (...) { self->state = -1; }
            }
        });
        state = static_cast<int32_t>(material.State());
        stage = None;
    }

    void update(bool active) {
        if (configuration && material && owns(owner, child)) {
            configuration.IsInputActive(active);
            state = static_cast<int32_t>(material.State());
        }
    }

    void close() noexcept {
        try { onState.revoke(); } catch (...) {}
        try { if (material) material.Close(); } catch (...) {}
        try { if (target) target.Root(nullptr); } catch (...) {}
        configuration = nullptr;
        material = nullptr;
        target = nullptr;
        compositor = nullptr;
        state = -1;
    }
};

template<class Function>
HRESULT dispatch(systemrt::DispatcherQueue const& queue, Function action) noexcept {
    try {
        auto done = std::make_shared<std::promise<HRESULT>>();
        auto future = done->get_future();
        if (!queue.TryEnqueue([done, action]() {
            try {
                action();
                done->set_value(S_OK);
            } catch (...) {
                done->set_value(winrt::to_hresult());
            }
        })) return HRESULT_FROM_WIN32(ERROR_OPERATION_ABORTED);
        if (future.wait_for(std::chrono::milliseconds(1500)) != std::future_status::ready)
            return HRESULT_FROM_WIN32(ERROR_TIMEOUT);
        return future.get();
    } catch (...) { return winrt::to_hresult(); }
}

struct Session {
    systemrt::DispatcherQueueController queue{nullptr};
    std::shared_ptr<Material> material;
    ~Session() {
        if (!queue) return;
        auto s = material;
        try {
            if (s) dispatch(queue.DispatcherQueue(), [s] { s->close(); });
            queue.ShutdownQueueAsync();
        } catch (...) {}
    }
};
} // namespace

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_mica_open(
    HWND owner, HWND child, BOOL dark, BOOL inputActive, void** handle, int32_t* failedStage) noexcept {
    if (!handle || !failedStage) return E_INVALIDARG;
    *handle = nullptr;
    *failedStage = Ownership;
    if (!owns(owner, child)) return HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE);
    try {
        Apartment apartment;
        *failedStage = Runtime;
        winrt::check_hresult(BellCaptionBootstrapForMaterial());
        auto s = std::make_unique<Session>();
        *failedStage = Queue;
        const DispatcherQueueOptions options{sizeof(DispatcherQueueOptions), DQTYPE_THREAD_DEDICATED, DQTAT_COM_STA};
        winrt::check_hresult(CreateDispatcherQueueController(options,
            reinterpret_cast<ABI::Windows::System::IDispatcherQueueController**>(winrt::put_abi(s->queue))));
        auto material = std::make_shared<Material>(owner, child);
        s->material = material;
        const HRESULT hr = dispatch(s->queue.DispatcherQueue(), [material, dark, inputActive] {
            material->open(dark != FALSE, inputActive != FALSE);
        });
        *failedStage = material->stage.load();
        if (FAILED(hr)) return hr;
        *handle = s.release();
        return S_OK;
    } catch (...) { return winrt::to_hresult(); }
}

extern "C" __declspec(dllexport) void WINAPI glasmio_appwindow_mica_update(void* handle, BOOL active) noexcept {
    if (!handle) return;
    auto& session = *static_cast<Session*>(handle);
    auto m = session.material;
    try {
        session.queue.DispatcherQueue().TryEnqueue([m, active] {
            try { m->update(active != FALSE); } catch (...) {}
        });
    } catch (...) {}
}

extern "C" __declspec(dllexport) int32_t WINAPI glasmio_appwindow_mica_state(void* handle) noexcept {
    return handle ? static_cast<Session*>(handle)->material->state.load() : -1;
}

extern "C" __declspec(dllexport) void WINAPI glasmio_appwindow_mica_close(void* handle) noexcept {
    if (!handle) return;
    try {
        Apartment apartment;
        std::unique_ptr<Session> s(static_cast<Session*>(handle));
    } catch (...) {}
}

