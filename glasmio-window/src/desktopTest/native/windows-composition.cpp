// Standalone Windows test for DWM material + premultiplied DirectComposition.
// This never requests a desktop image. The shader input is an app-owned texture.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <dwmapi.h>
#include <d3d11.h>
#include <d3dcompiler.h>
#include <dxgi1_2.h>
#include <dcomp.h>
#include <wrl/client.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <stdexcept>

using Microsoft::WRL::ComPtr;
static constexpr DWORD kBackdropAttribute = 38;

static void check(HRESULT hr, const char* operation) {
    if (FAILED(hr)) {
        std::fprintf(stderr, "%s: 0x%08lX\n", operation, static_cast<unsigned long>(hr));
        throw std::runtime_error(operation);
    }
}

static ComPtr<ID3DBlob> shader(const char* source, const char* entry, const char* profile) {
    ComPtr<ID3DBlob> bytecode, error;
    HRESULT hr = D3DCompile(source, std::strlen(source), nullptr, nullptr, nullptr, entry,
                            profile, D3DCOMPILE_ENABLE_STRICTNESS, 0, &bytecode, &error);
    if (FAILED(hr) && error) std::fputs(static_cast<const char*>(error->GetBufferPointer()), stderr);
    check(hr, entry);
    return bytecode;
}

struct Probe {
    ComPtr<ID3D11Device> device;
    ComPtr<ID3D11DeviceContext> context;
    ComPtr<IDXGISwapChain1> swap;
    ComPtr<IDCompositionDevice> compositor;
    ComPtr<IDCompositionTarget> target;
    ComPtr<IDCompositionVisual> visual;
    ComPtr<ID3D11VertexShader> vs;
    ComPtr<ID3D11PixelShader> ps;
    ComPtr<ID3D11ShaderResourceView> shaderInput;
    UINT width = 0, height = 0;

    void initialize(HWND window) {
        check(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
            D3D11_CREATE_DEVICE_BGRA_SUPPORT, nullptr, 0, D3D11_SDK_VERSION,
            &device, nullptr, &context), "D3D11CreateDevice (hardware)");
        ComPtr<IDXGIDevice> dxgi;
        check(device.As(&dxgi), "IDXGIDevice");
        ComPtr<IDXGIAdapter> adapter;
        check(dxgi->GetAdapter(&adapter), "GetAdapter");
        DXGI_ADAPTER_DESC adapterDesc{};
        check(adapter->GetDesc(&adapterDesc), "GetDesc");
        std::printf("Hardware adapter: vendor %04lX, device %04lX\n",
                    static_cast<unsigned long>(adapterDesc.VendorId), static_cast<unsigned long>(adapterDesc.DeviceId));
        ComPtr<IDXGIFactory2> factory;
        check(adapter->GetParent(IID_PPV_ARGS(&factory)), "IDXGIFactory2");
        RECT rect{};
        GetClientRect(window, &rect);
        width = rect.right;
        height = rect.bottom;
        DXGI_SWAP_CHAIN_DESC1 desc{};
        desc.Width = width;
        desc.Height = height;
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        desc.BufferCount = 2;
        desc.Scaling = DXGI_SCALING_STRETCH;
        desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_SEQUENTIAL;
        desc.AlphaMode = DXGI_ALPHA_MODE_PREMULTIPLIED;
        check(factory->CreateSwapChainForComposition(device.Get(), &desc, nullptr, &swap),
              "CreateSwapChainForComposition");
        check(DCompositionCreateDevice(dxgi.Get(), IID_PPV_ARGS(&compositor)), "DCompositionCreateDevice");
        check(compositor->CreateTargetForHwnd(window, TRUE, &target), "CreateTargetForHwnd");
        check(compositor->CreateVisual(&visual), "CreateVisual");
        check(visual->SetContent(swap.Get()), "SetContent");
        check(target->SetRoot(visual.Get()), "SetRoot");
        check(compositor->Commit(), "Commit");

        static constexpr char hlsl[] = R"HLSL(
Texture2D<float4> appPixels : register(t0);
float4 vs(uint vertex : SV_VertexID) : SV_POSITION {
    float2 p = float2((vertex << 1) & 2, vertex & 2);
    return float4(p.x * 2 - 1, 1 - p.y * 2, 0, 1);
}
float4 ps(float4 position : SV_POSITION) : SV_TARGET {
    int2 p = int2(position.xy);
    if (p.x < 24 || p.y < 24 || p.x > 410 || p.y > 124) return 0;
    float3 rgb = appPixels.Load(int3((p.x / 24) & 1, 0, 0)).rgb;
    return float4(rgb * 0.75, 0.75);
}
)HLSL";
        const auto v = shader(hlsl, "vs", "vs_4_0");
        const auto p = shader(hlsl, "ps", "ps_4_0");
        check(device->CreateVertexShader(v->GetBufferPointer(), v->GetBufferSize(), nullptr, &vs), "CreateVertexShader");
        check(device->CreatePixelShader(p->GetBufferPointer(), p->GetBufferSize(), nullptr, &ps), "CreatePixelShader");

        D3D11_TEXTURE2D_DESC source{};
        source.Width = 2;
        source.Height = 1;
        source.MipLevels = source.ArraySize = source.SampleDesc.Count = 1;
        source.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        source.Usage = D3D11_USAGE_IMMUTABLE;
        source.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        const unsigned char pixels[8] = {255, 40, 0, 255, 0, 55, 255, 255};
        const D3D11_SUBRESOURCE_DATA upload{pixels, sizeof pixels, 0};
        ComPtr<ID3D11Texture2D> appTexture;
        check(device->CreateTexture2D(&source, &upload, &appTexture), "Create app-owned texture");
        check(device->CreateShaderResourceView(appTexture.Get(), nullptr, &shaderInput), "Create shader resource view");
    }

    void render(UINT w, UINT h, bool verify = false) {
        if (!swap || w == 0 || h == 0) return;
        if (w != width || h != height) {
            context->ClearState();
            context->Flush();
            check(swap->ResizeBuffers(0, w, h, DXGI_FORMAT_UNKNOWN, 0), "ResizeBuffers");
            width = w;
            height = h;
        }
        ComPtr<ID3D11Texture2D> backbuffer;
        check(swap->GetBuffer(0, IID_PPV_ARGS(&backbuffer)), "GetBuffer (app backbuffer)");
        ComPtr<ID3D11RenderTargetView> rtv;
        check(device->CreateRenderTargetView(backbuffer.Get(), nullptr, &rtv), "CreateRenderTargetView");
        ID3D11RenderTargetView* rtvs[] = {rtv.Get()};
        context->OMSetRenderTargets(1, rtvs, nullptr);
        D3D11_VIEWPORT viewport{0, 0, float(w), float(h), 0, 1};
        context->RSSetViewports(1, &viewport);
        context->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        context->VSSetShader(vs.Get(), nullptr, 0);
        context->PSSetShader(ps.Get(), nullptr, 0);
        ID3D11ShaderResourceView* inputs[] = {shaderInput.Get()};
        context->PSSetShaderResources(0, 1, inputs);
        context->Draw(3, 0);
        context->OMSetRenderTargets(0, nullptr, nullptr);

        // Test our own buffer before presentation: zero alpha in the clear
        // region and two different premultiplied samples from our texture.
        if (verify) {
            D3D11_TEXTURE2D_DESC read{};
            backbuffer->GetDesc(&read);
            read.Usage = D3D11_USAGE_STAGING;
            read.BindFlags = read.MiscFlags = 0;
            read.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
            ComPtr<ID3D11Texture2D> staging;
            check(device->CreateTexture2D(&read, nullptr, &staging), "Create test readback texture");
            context->CopyResource(staging.Get(), backbuffer.Get());
            D3D11_MAPPED_SUBRESOURCE mapped{};
            check(context->Map(staging.Get(), 0, D3D11_MAP_READ, 0, &mapped), "Map app buffer");
            const auto* bytes = static_cast<const unsigned char*>(mapped.pData);
            const auto* blue = bytes + mapped.RowPitch * 28 + 28 * 4;
            const auto* red = bytes + mapped.RowPitch * 28 + 50 * 4;
            const bool pass = bytes[0] == 0 && bytes[1] == 0 && bytes[2] == 0 && bytes[3] == 0 &&
                              blue[0] == 191 && blue[2] == 0 && blue[3] == 191 &&
                              red[0] == 0 && red[2] == 191 && red[3] == 191;
            context->Unmap(staging.Get(), 0);
            if (!pass) throw std::runtime_error("App GPU texture / premultiplied alpha check failed");
            std::puts("PASS: shader sampled app-owned GPU texture; verified transparent and premultiplied pixels.");
        }
        check(swap->Present(1, 0), "Present");
    }

    ~Probe() {
        if (context) context->ClearState();
        if (target) target->SetRoot(nullptr);
        if (compositor) compositor->Commit();
    }
};

static Probe* active = nullptr;
static bool paintFailed = false;
static void material(HWND hwnd, int requested) {
    check(DwmSetWindowAttribute(hwnd, kBackdropAttribute, &requested, sizeof requested), "DwmSetWindowAttribute (Windows 11 build 22621+)");
    int actual = 0;
    check(DwmGetWindowAttribute(hwnd, kBackdropAttribute, &actual, sizeof actual), "DwmGetWindowAttribute");
    if (actual != requested) throw std::runtime_error("DWM did not retain the requested material");
    std::printf("DWM acknowledged %s. Inspect OS rendering separately.\n",
                actual == 2 ? "Mica" : actual == 3 ? "Acrylic" : "None");
}

static LRESULT CALLBACK callback(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
    try {
        switch (msg) {
            case WM_SIZE:
                if (active) active->render(LOWORD(l), HIWORD(l));
                return 0;
            case WM_DPICHANGED: {
                const auto* r = reinterpret_cast<const RECT*>(l);
                SetWindowPos(hwnd, nullptr, r->left, r->top, r->right - r->left, r->bottom - r->top,
                             SWP_NOACTIVATE | SWP_NOZORDER);
                return 0;
            }
            case WM_KEYDOWN:
                if (w == 'M') material(hwnd, 2);
                if (w == 'A') material(hwnd, 3);
                if (w == 'N') material(hwnd, 1);
                if (w == VK_ESCAPE) DestroyWindow(hwnd);
                return 0;
            case WM_DESTROY:
                PostQuitMessage(0);
                return 0;
        }
    } catch (const std::exception& error) {
        std::fprintf(stderr, "%s\n", error.what());
        paintFailed = true;
        PostQuitMessage(1);
        return 0;
    }
    return DefWindowProcW(hwnd, msg, w, l);
}

int main(int argc, char** argv) {
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    const auto instance = GetModuleHandleW(nullptr);
    WNDCLASSW wc{};
    wc.hInstance = instance;
    wc.lpfnWndProc = callback;
    wc.lpszClassName = L"GlasmioDwmProbe";
    wc.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
    if (!RegisterClassW(&wc)) return 1;
    const DWORD exstyle = argc == 2 && std::strcmp(argv[1], "--no-redirection") == 0 ? WS_EX_NOREDIRECTIONBITMAP : 0;
    HWND hwnd = CreateWindowExW(exstyle, wc.lpszClassName, L"Glasmio Windows: M Mica / A Acrylic / N None",
        WS_OVERLAPPEDWINDOW, CW_USEDEFAULT, CW_USEDEFAULT, 570, 420, nullptr, nullptr, instance, nullptr);
    if (!hwnd) return 1;
    try {
        const MARGINS sheet{-1, -1, -1, -1};
        check(DwmExtendFrameIntoClientArea(hwnd, &sheet), "DwmExtendFrameIntoClientArea");
        material(hwnd, 2);
        Probe probe;
        probe.initialize(hwnd);
        active = &probe;
        ShowWindow(hwnd, SW_SHOW);
        probe.render(probe.width, probe.height, true);
        MSG message{};
        while (GetMessageW(&message, nullptr, 0, 0) > 0) {
            TranslateMessage(&message);
            DispatchMessageW(&message);
        }
        active = nullptr;
    } catch (const std::exception& error) {
        active = nullptr;
        std::fprintf(stderr, "%s\n", error.what());
        paintFailed = true;
    }
    if (IsWindow(hwnd)) DestroyWindow(hwnd);
    return paintFailed ? 1 : 0;
}
