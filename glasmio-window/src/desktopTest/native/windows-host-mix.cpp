// Standalone native WinRT compositor harness. Do not install it over Skiko's HWND.
// Its only external pixels are an OS-owned HostBackdropBrush. No readback or capture.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <unknwn.h>
#include <dwmapi.h>
#include <d3d11_1.h>
#include <dxgi1_2.h>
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
#include <winrt/Windows.UI.h>
#include <array>
#include <cstdio>
#include <cstring>
#include <set>
#include <vector>

namespace comp = winrt::Windows::UI::Composition;
namespace fx = winrt::Windows::Graphics::Effects;
namespace foundation = winrt::Windows::Foundation;
namespace systemrt = winrt::Windows::System;
namespace abi = ABI::Windows::Graphics::Effects;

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

static fx::IGraphicsEffect join(const fx::IGraphicsEffectSource& host, const fx::IGraphicsEffectSource& app) {
    return winrt::make<Effect>(CLSID_D2D1Composite, std::vector{host, app},
        std::vector{foundation::PropertyValue::CreateUInt32(D2D1_COMPOSITE_MODE_SOURCE_OVER)});
}

static fx::IGraphicsEffect gaussian(const fx::IGraphicsEffectSource& source) {
    using PV = foundation::PropertyValue;
    return winrt::make<Effect>(CLSID_D2D1GaussianBlur, std::vector{source},
        std::vector{PV::CreateSingle(15.0f), PV::CreateUInt32(D2D1_GAUSSIANBLUR_OPTIMIZATION_BALANCED),
                    PV::CreateUInt32(D2D1_BORDER_MODE_HARD)});
}

static fx::IGraphicsEffect arithmetic(const fx::IGraphicsEffectSource& a, const fx::IGraphicsEffectSource& b,
                                      std::array<float, 4> coefs) {
    using PV = foundation::PropertyValue;
    return winrt::make<Effect>(CLSID_D2D1ArithmeticComposite, std::vector{a, b},
        std::vector{PV::CreateSingleArray(coefs), PV::CreateBoolean(true)});
}

static void status(char const* stage, winrt::hresult_error const& error) {
    std::fprintf(stderr, "%s failed (HRESULT 0x%08lX): %ls\n",
                 stage, static_cast<unsigned long>(error.code().value), error.message().c_str());
}

struct Demo {
    winrt::com_ptr<ID3D11Device> device;
    winrt::com_ptr<ID3D11DeviceContext1> context;
    winrt::com_ptr<IDXGIFactory2> factory;
    comp::Compositor compositor{nullptr};
    comp::Desktop::DesktopWindowTarget target{nullptr};
    comp::ContainerVisual root{nullptr};
    comp::SpriteVisual frame{nullptr}, maskedVisual{nullptr};
    comp::CompositionColorBrush color{nullptr};
    comp::CompositionSurfaceBrush directApp{nullptr};
    comp::CompositionEffectBrush hostOnly{nullptr};
    comp::CompositionEffectBrush maskedSharp{nullptr};
    comp::CompositionMaskBrush maskedBlur{nullptr};
    comp::ICompositionSurface appSurface{nullptr};
    comp::CompositionEffectBrush raw{nullptr}, blur{nullptr}, gradient{nullptr};
    winrt::com_ptr<IDXGISwapChain1> appChain, inChain, outChain, maskChain;
    unsigned frameIndex = 0;
    bool animate = true;
    int activeMode = 0;
    HWND visualWindow = nullptr;

    void buildGpu() {
        winrt::com_ptr<ID3D11DeviceContext> immediate;
        winrt::check_hresult(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
            nullptr, 0, D3D11_SDK_VERSION, device.put(), nullptr, immediate.put()));
        context = immediate.as<ID3D11DeviceContext1>();
        DXGI_ADAPTER_DESC desc{};
        winrt::com_ptr<IDXGIAdapter> adapter;
        winrt::check_hresult(device.as<IDXGIDevice>()->GetAdapter(adapter.put()));
        winrt::check_hresult(adapter->GetDesc(&desc));
        winrt::check_hresult(adapter->GetParent(IID_PPV_ARGS(factory.put())));
        std::printf("Hardware adapter: %04lX:%04lX\n",
                    static_cast<unsigned long>(desc.VendorId), static_cast<unsigned long>(desc.DeviceId));
    }

    winrt::com_ptr<IDXGISwapChain1> makeChain(UINT w, UINT h) {
        DXGI_SWAP_CHAIN_DESC1 desc{};
        desc.Width = w;
        desc.Height = h;
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        desc.BufferCount = 2;
        desc.Scaling = DXGI_SCALING_STRETCH;
        desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_SEQUENTIAL;
        desc.AlphaMode = DXGI_ALPHA_MODE_PREMULTIPLIED;
        winrt::com_ptr<IDXGISwapChain1> swap;
        winrt::check_hresult(factory->CreateSwapChainForComposition(device.get(), &desc, nullptr, swap.put()));
        return swap;
    }

    comp::ICompositionSurface makeSurface(IDXGISwapChain1* swap) {
        comp::ICompositionSurface surface{nullptr};
        winrt::check_hresult(compositor.as<ABI::Windows::UI::Composition::ICompositorInterop>()->CreateCompositionSurfaceForSwapChain(
            swap, reinterpret_cast<ABI::Windows::UI::Composition::ICompositionSurface**>(winrt::put_abi(surface))));
        return surface;
    }

    comp::CompositionSurfaceBrush toBrush(comp::ICompositionSurface const& surface) {
        auto brush = compositor.CreateSurfaceBrush(surface);
        brush.Stretch(comp::CompositionStretch::Fill);
        return brush;
    }

    void presentRamp(IDXGISwapChain1* swap, bool reverse) {
        // Same premultiplied value in B, G, R and A. No color readback.
        std::array<uint32_t, 2 * 256> values{};
        for (uint32_t y = 0; y < 256; ++y) {
            const uint32_t t = reverse ? 255 - y : y;
            values[y * 2] = values[y * 2 + 1] = t * 0x01010101u;
        }
        winrt::com_ptr<ID3D11Texture2D> buffer;
        winrt::check_hresult(swap->GetBuffer(0, IID_PPV_ARGS(buffer.put())));
        context->UpdateSubresource(buffer.get(), 0, nullptr, values.data(), 2 * sizeof(uint32_t), 0);
        winrt::check_hresult(swap->Present(0, 0));
    }

    void tick() {
        winrt::com_ptr<ID3D11Texture2D> buffer;
        winrt::check_hresult(appChain->GetBuffer(0, IID_PPV_ARGS(buffer.put())));
        winrt::com_ptr<ID3D11RenderTargetView> view;
        winrt::check_hresult(device->CreateRenderTargetView(buffer.get(), nullptr, view.put()));
        const float clear[4] = {0.f, 0.f, 0.f, 0.f};
        const float red[4] = {.68f, .08f, .16f, .72f};
        const float blue[4] = {.04f, .33f, .68f, .72f};
        context->ClearRenderTargetView(view.get(), clear);
        const LONG phase = static_cast<LONG>(frameIndex++ % 64);
        for (LONG n = 0; n < 5; ++n) {
            const LONG x = n * 64 + phase;
            D3D11_RECT rect{x, 32, x + 25, 224};
            context->ClearView(view.get(), n % 2 ? red : blue, &rect, 1);
        }
        const HRESULT hr = appChain->Present(0, 0);
        winrt::check_hresult(hr);
        if (frameIndex == 1 || frameIndex % 120 == 0) {
            std::printf("GPU frame %u, Present HRESULT 0x%08lX, active mode %d.\n",
                        frameIndex, static_cast<unsigned long>(hr), activeMode);
        }
    }

    void resize(HWND window) {
        RECT r{};
        GetClientRect(window, &r);
        const winrt::Windows::Foundation::Numerics::float2 size{
            static_cast<float>(r.right), static_cast<float>(r.bottom)};
        if (root) root.Size(size);
        if (frame) frame.Size(size);
        if (maskedVisual) maskedVisual.Size(size);
    }

    static fx::IGraphicsEffect sourceOver(wchar_t const* hostName, wchar_t const* appName,
                                         bool makeOpaque = false) {
        // New effect and parameter nodes on *every* call; Windows rejects DAGs.
        fx::IGraphicsEffectSource host = comp::CompositionEffectSourceParameter{hostName};
        if (makeOpaque) {
            // Constant opaque base (not a third source parameter). A mask
            // crossfades exactly only if the blurred branch is fully opaque.
            std::array const rgba{0.07f, 0.09f, 0.13f, 1.0f};
            auto floor = winrt::make<Effect>(CLSID_D2D1Flood, std::vector<fx::IGraphicsEffectSource>{},
                std::vector{foundation::PropertyValue::CreateSingleArray(rgba)});
            host = join(floor.as<fx::IGraphicsEffectSource>(), host).as<fx::IGraphicsEffectSource>();
        }
        return join(host, comp::CompositionEffectSourceParameter{appName});
    }

    using Input = std::pair<wchar_t const*, comp::CompositionBrush>;

    static void verifyEffectTree(fx::IGraphicsEffect const& graph) {
        std::set<::IUnknown*> identities;
        const auto visit = [&](auto const& self, winrt::com_ptr<::IUnknown> const& node) -> void {
            // COM identities, not just interface pointer addresses, must be unique.
            if (!identities.insert(node.get()).second) {
                throw winrt::hresult_error(E_INVALIDARG, L"Repeated object in local effect tree");
            }
            if (auto effect = node.try_as<abi::IGraphicsEffectD2D1Interop>()) {
                UINT count = 0;
                winrt::check_hresult(effect->GetSourceCount(&count));
                for (UINT i = 0; i < count; ++i) {
                    winrt::com_ptr<abi::IGraphicsEffectSource> source;
                    winrt::check_hresult(effect->GetSource(i, source.put()));
                    self(self, source.as<::IUnknown>());
                }
            }
        };
        visit(visit, graph.as<::IUnknown>());
    }

    comp::CompositionEffectBrush createBrush(fx::IGraphicsEffect const& graph,
                                              std::initializer_list<Input> sources) {
        verifyEffectTree(graph);
        auto factory = compositor.CreateEffectFactory(graph);
        winrt::check_hresult(factory.ExtendedError());
        auto brush = factory.CreateBrush();
        for (auto const& [name, source] : sources) {
            try {
                brush.SetSourceParameter(name, source);
            } catch (winrt::hresult_error const&) {
                std::fprintf(stderr, "Could not bind effect source: %ls\n", name);
                throw;
            }
        }
        return brush;
    }

    template<class Build>
    static void attempt(char const* mode, comp::CompositionEffectBrush& destination, Build build) {
        try {
            destination = build();
            std::printf("%s: effect factory and sources accepted.\n", mode);
        } catch (winrt::hresult_error const& error) {
            status(mode, error);
        }
    }

    void setMode(char const* name, comp::CompositionEffectBrush const& brush) {
        if (!brush) {
            std::fprintf(stderr, "%s unavailable; see startup diagnostic. Keeping current mode.\n", name);
            return;
        }
        if (maskedVisual) maskedVisual.IsVisible(false);
        frame.Brush(brush);
        std::printf("Showing %s.\n", name);
    }

    void setGradient() {
        if (maskedSharp && maskedBlur) {
            frame.Brush(maskedSharp);
            maskedVisual.Brush(maskedBlur);
            maskedVisual.IsVisible(true);
            std::puts("Showing Mode 3 (compositor mask, opaque mixed branches).");
        } else {
            std::fputs("Mode 3 unavailable; see startup diagnostics. Keeping current mode.\n", stderr);
        }
    }

    void select(int mode) {
        const char* description = nullptr;
        comp::CompositionBrush brush{nullptr};
        switch (mode) {
            case 0: description = "Mode 0 (solid pink, no sampled inputs)"; brush = color; break;
            case 1: description = "Mode 1 (sharp mix)"; brush = raw; break;
            case 2: description = "Mode 2 (uniform blurred mix)"; brush = blur; break;
            case 3:
                setGradient();
                if (maskedSharp && maskedBlur) activeMode = 3;
                return;
            case 4: description = "Mode 4 (app surface, no effect)"; brush = directApp; break;
            case 5: description = "Mode 5 (HostBackdrop plus Gaussian only)"; brush = hostOnly; break;
            case 6: description = "Mode 6 (experimental single-effect gradient)"; brush = gradient; break;
        }
        if (!brush) {
            if (description) std::fprintf(stderr, "%s unavailable; keeping mode %d.\n", description, activeMode);
            return;
        }
        maskedVisual.IsVisible(false);
        frame.Brush(brush);
        activeMode = mode;
        std::printf("Showing %s.\n", description);
    }

    void logPlacement(HWND parent) const {
        RECT r{};
        GetClientRect(parent, &r);
        const auto rootSize = root.Size();
        const auto spriteSize = frame.Size();
        std::printf("Parent client %ldx%ld, root %.0fx%.0f, sprite %.0fx%.0f, target.topmost=%u, display=%d.\n",
                    r.right, r.bottom, rootSize.x, rootSize.y, spriteSize.x, spriteSize.y,
                    unsigned(target.IsTopmost()), int(IsWindowVisible(parent)));
    }

    void init(HWND window, bool topmost, bool solidOnly) {
        visualWindow = window;
        const BOOL allowed = TRUE;
        winrt::check_hresult(DwmSetWindowAttribute(window, DWMWA_USE_HOSTBACKDROPBRUSH, &allowed, sizeof allowed));
        const DWM_SYSTEMBACKDROP_TYPE disabled = DWMSBT_NONE;
        winrt::check_hresult(DwmSetWindowAttribute(window, DWMWA_SYSTEMBACKDROP_TYPE, &disabled, sizeof disabled));
        compositor = comp::Compositor();
        using TargetAbi = ABI::Windows::UI::Composition::Desktop::IDesktopWindowTarget;
        winrt::check_hresult(compositor.as<ABI::Windows::UI::Composition::Desktop::ICompositorDesktopInterop>()->
            CreateDesktopWindowTarget(window, topmost ? TRUE : FALSE,
                reinterpret_cast<TargetAbi**>(winrt::put_abi(target))));
        std::puts("DesktopWindowTarget Create HRESULT S_OK.");

        root = compositor.CreateContainerVisual();
        frame = compositor.CreateSpriteVisual();
        maskedVisual = compositor.CreateSpriteVisual();
        maskedVisual.IsVisible(false);
        root.Children().InsertAtTop(frame);
        root.Children().InsertAtTop(maskedVisual);
        color = compositor.CreateColorBrush({255, 235, 70, 130});
        select(0);
        resize(window);
        target.Root(root);
        logPlacement(window);
        if (solidOnly) return;
        buildGpu();
        appChain = makeChain(384, 256);
        appSurface = makeSurface(appChain.get());
        directApp = toBrush(appSurface);
        tick();
        attempt("Mode 5 (host-only)", hostOnly, [&] {
            const comp::CompositionEffectSourceParameter host{L"HostOnly"};
            return createBrush(gaussian(host.as<fx::IGraphicsEffectSource>()),
                               {{L"HostOnly", compositor.CreateHostBackdropBrush()}});
        });

        // Compile separate factories so a driver/OS rejection of one mode is
        // not fatal to the rest. Each factory receives its own effect nodes.
        attempt("Mode 1 (sharp)", raw, [&] {
            return createBrush(sourceOver(L"Host", L"App"),
                              {{L"Host", compositor.CreateHostBackdropBrush()}, {L"App", toBrush(appSurface)}});
        });
        attempt("Mode 2 (uniform blur)", blur, [&] {
            return createBrush(gaussian(sourceOver(L"Host", L"App").as<fx::IGraphicsEffectSource>()),
                              {{L"Host", compositor.CreateHostBackdropBrush()}, {L"App", toBrush(appSurface)}});
        });
        attempt("Mode 6 (experimental single effect, four named sources)", gradient, [&] {
            inChain = makeChain(2, 256);
            outChain = makeChain(2, 256);
            const auto fadeIn = toBrush(makeSurface(inChain.get()));
            const auto fadeOut = toBrush(makeSurface(outChain.get()));
            presentRamp(inChain.get(), false);
            presentRamp(outChain.get(), true);

            // Sharp*(1-t) + Gaussian(Sharp)*t in premultiplied RGBA. The two
            // SourceOver nodes and all leaves are distinct. Both branches
            // bind the same Host and App names: a total of four unique named
            // inputs including the two ramp names. If Windows counts leaf
            // occurrences instead, use the mask path below.
            auto sharp = sourceOver(L"Host", L"App");
            auto filtered = gaussian(sourceOver(L"Host", L"App").as<fx::IGraphicsEffectSource>());
            auto weightedSharp = arithmetic(sharp.as<fx::IGraphicsEffectSource>(),
                comp::CompositionEffectSourceParameter{L"RampOut"}, {1, 0, 0, 0});
            auto weightedBlur = arithmetic(filtered.as<fx::IGraphicsEffectSource>(),
                comp::CompositionEffectSourceParameter{L"RampIn"}, {1, 0, 0, 0});
            return createBrush(arithmetic(weightedSharp.as<fx::IGraphicsEffectSource>(),
                weightedBlur.as<fx::IGraphicsEffectSource>(), {0, 1, 1, 0}),
                {{L"Host", compositor.CreateHostBackdropBrush()}, {L"App", toBrush(appSurface)},
                 {L"RampIn", fadeIn}, {L"RampOut", fadeOut}});
        });

        // The single factory accepts this effect on real hardware but can
        // still render an empty visual. Build the native mask independently.
        {
            try {
                auto sharp = createBrush(sourceOver(L"Host", L"App", true),
                    {{L"Host", compositor.CreateHostBackdropBrush()}, {L"App", toBrush(appSurface)}});
                auto blurred = createBrush(gaussian(sourceOver(L"Host", L"App", true).as<fx::IGraphicsEffectSource>()),
                    {{L"Host", compositor.CreateHostBackdropBrush()}, {L"App", toBrush(appSurface)}});
                auto mask = compositor.CreateMaskBrush();
                mask.Source(blurred);
                // CompositionMaskBrush documents SurfaceBrush as the alpha
                // mask. Keep that route even on SDKs with gradient Brush support.
                maskChain = makeChain(2, 256);
                auto maskSurface = toBrush(makeSurface(maskChain.get()));
                presentRamp(maskChain.get(), false);
                mask.Mask(maskSurface);
                maskedSharp = sharp;
                maskedBlur = mask;
                std::puts("Mode 3 (compositor mask): two 2-source factories and mask accepted.");
            } catch (winrt::hresult_error const& error) {
                status("Mode 3 (compositor mask)", error);
            }
        }

        std::puts("Inspect the host and animated app surface on Windows. Factory acceptance is not a visual result.");
    }
};

static Demo* demo = nullptr;
static bool failed = false;

static LRESULT CALLBACK process(HWND window, UINT message, WPARAM w, LPARAM l) {
    try {
        switch (message) {
            case WM_KEYDOWN:
                if (demo) {
                    if (w >= '0' && w <= '6') demo->select(int(w - '0'));
                    if (w == VK_SPACE) demo->animate = !demo->animate;
                }
                if (w == VK_ESCAPE) DestroyWindow(window);
                return 0;
            case WM_TIMER:
                if (demo && demo->animate && !IsIconic(window)) demo->tick();
                return 0;
            case WM_SIZE:
                if (demo) {
                    demo->resize(window);
                    demo->logPlacement(window);
                }
                return 0;
            case WM_DPICHANGED: {
                auto const* r = reinterpret_cast<RECT const*>(l);
                SetWindowPos(window, nullptr, r->left, r->top, r->right - r->left, r->bottom - r->top,
                             SWP_NOACTIVATE | SWP_NOZORDER);
                return 0;
            }
            case WM_DESTROY:
                KillTimer(window, 1);
                PostQuitMessage(0);
                return 0;
        }
    } catch (winrt::hresult_error const& error) {
        status("Window update", error);
        failed = true;
        PostQuitMessage(1);
        return 0;
    }
    return DefWindowProcW(window, message, w, l);
}

int main(int argc, char** argv) {
    bool useRedirection = false;
    bool topmost = true;
    bool solidOnly = false;
    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--redirection") == 0) useRedirection = true;
        else if (std::strcmp(argv[i], "--lower-target") == 0) topmost = false;
        else if (std::strcmp(argv[i], "--solid-only") == 0) solidOnly = true;
        else {
            std::fprintf(stderr, "Unrecognized argument: %s\n", argv[i]);
            return 2;
        }
    }
    HWND window = nullptr;
    try {
        winrt::init_apartment(winrt::apartment_type::single_threaded);
        systemrt::DispatcherQueueController dispatcher{nullptr};
        const DispatcherQueueOptions opts{sizeof(DispatcherQueueOptions), DQTYPE_THREAD_CURRENT, DQTAT_COM_NONE};
        winrt::check_hresult(CreateDispatcherQueueController(opts,
            reinterpret_cast<ABI::Windows::System::IDispatcherQueueController**>(winrt::put_abi(dispatcher))));
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        const auto module = GetModuleHandleW(nullptr);
        WNDCLASSW wc{};
        wc.hInstance = module;
        wc.lpfnWndProc = process;
        wc.lpszClassName = L"GlasmioHostMixProbe";
        wc.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
        if (!RegisterClassW(&wc)) winrt::throw_last_error();
        window = CreateWindowExW(useRedirection ? 0 : WS_EX_NOREDIRECTIONBITMAP, wc.lpszClassName,
            L"Glasmio: 0 solid, 1 sharp, 2 blur, 3 masked gradient, 4 app, 5 host, 6 experimental",
            WS_OVERLAPPEDWINDOW, CW_USEDEFAULT, CW_USEDEFAULT, 660, 460, nullptr, nullptr, module, nullptr);
        if (!window) winrt::throw_last_error();
        Demo application;
        application.init(window, topmost, solidOnly);
        demo = &application;
        ShowWindow(window, SW_SHOW);
        UpdateWindow(window);
        application.resize(window);
        application.logPlacement(window);
        if (!solidOnly) application.tick();
        std::printf("DwmFlush after show HRESULT 0x%08lX.\n", static_cast<unsigned long>(DwmFlush()));
        if (!SetTimer(window, 1, 32, nullptr)) winrt::throw_last_error();
        MSG msg{};
        BOOL result;
        while ((result = GetMessageW(&msg, nullptr, 0, 0)) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        demo = nullptr;
        if (result == -1) winrt::throw_last_error();
        return failed ? 1 : 0;
    } catch (winrt::hresult_error const& error) {
        demo = nullptr;
        status("Host/app compositor probe", error);
        if (window && IsWindow(window)) DestroyWindow(window);
        return 1;
    }
}
