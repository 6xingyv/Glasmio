// SPDX-License-Identifier: Apache-2.0
// Only Bell's own decorated HWND. See native_caption's same-process window-proc
// dispatch for the original pattern; no old frame procedure/options are installed.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include "BellCaption.h"
#include "BellPointerInput.h"
#include <atomic>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>
#include <limits>
#include <utility>
#include <string>
#include <shobjidl_core.h>
#include <winrt/Windows.ApplicationModel.DataTransfer.h>
#include <winrt/Windows.Foundation.h>

namespace {
enum class State : int32_t { Pending, Ready, Fallback, Closed };
enum Request : unsigned { Open=1, Layout=2, Regions=4, Close=8, Appearance=16, Input=32 };
struct Snapshot {
    int32_t status, hr, stage;
    BellCaptionLayout layout{};
};
static_assert(sizeof(Snapshot)==9*sizeof(int32_t));
namespace transfer = winrt::Windows::ApplicationModel::DataTransfer;
using Uri = winrt::Windows::Foundation::Uri;
struct ShareRequest {
    std::wstring title, text;
    bool isLink;
    uint64_t ticket;
    std::atomic<bool> handled{};
};
struct SharePayload {
    winrt::hstring title, text;
    Uri uri{nullptr};
};
struct ShareData {
    std::mutex lock;
    std::unique_ptr<SharePayload> payload;
};
struct ShareSession {
    winrt::com_ptr<IDataTransferManagerInterop> interop;
    transfer::DataTransferManager manager{nullptr};
    winrt::event_token token{};
    bool initialized=false, subscribed=false;
    std::shared_ptr<ShareData> data=std::make_shared<ShareData>();

    ~ShareSession() {
        if(subscribed) manager.DataRequested(token);
        manager=nullptr;
        interop=nullptr;
        if(initialized) winrt::uninit_apartment();
    }
    void start(HWND hwnd) {
        winrt::init_apartment(winrt::apartment_type::single_threaded);
        initialized=true;
        interop=winrt::get_activation_factory<transfer::DataTransferManager,IDataTransferManagerInterop>();
        winrt::check_hresult(interop->GetForWindow(hwnd,winrt::guid_of<transfer::IDataTransferManager>(),
                                                  winrt::put_abi(manager)));
        token=manager.DataRequested([state=data](auto const&,transfer::DataRequestedEventArgs const& args) {
            std::unique_ptr<SharePayload> payload;
            { std::scoped_lock lock(state->lock); payload=std::move(state->payload); }
            if(!payload) return;
            auto package=args.Request().Data();
            package.Properties().Title(payload->title);
            if(payload->uri) package.SetWebLink(payload->uri);
            else package.SetText(payload->text);
            package.RequestedOperation(transfer::DataPackageOperation::Copy);
        });
        subscribed=true;
    }
};
struct Entry {
    HWND hwnd{};
    uint64_t generation{};
    WNDPROC previous{};
    std::atomic<unsigned> pending{};
    std::atomic<bool> closing{}, captionRequested{};
    std::atomic<int> captionAppearance{-1};
    std::mutex shareCall;
    std::shared_ptr<ShareRequest> shareRequest;
    std::shared_ptr<ShareSession> shareSession; // accessed only on the HWND owner
    UINT_PTR shareTimer{};
    ULONGLONG shareExpires{};
    bool showingShare=false;
    std::mutex exchange;
    Snapshot snapshot{0,0,0,{}};
    struct PointerRequest {
        HWND canvas{};
        bell::pointer_input::Notify notify{};
    } pointerRequest;
    std::unique_ptr<bell::pointer_input::State> pointerInput; // native owner thread only
    std::vector<RECT> drag, pass;
    bool attached=false, opening=false; // window-owner thread only
};
std::mutex mapLock;
std::unordered_map<HWND, std::shared_ptr<Entry>> entries;
std::atomic<uint64_t> sequence{0};
thread_local UINT_PTR shutdownTimer{};
thread_local unsigned shutdownTicks{};
LRESULT CALLBACK ownerProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

UINT messageId() {
    static UINT message=RegisterWindowMessageW(L"Glasmio.AppWindow.Caption.21EC9713.1");
    return message;
}
UINT shareMessageId() {
    static UINT message=RegisterWindowMessageW(L"Glasmio.AppWindow.Share.21EC9713.1");
    return message;
}
bool isLocalOwner(HWND hwnd) noexcept {
    DWORD pid{};
    return GetWindowThreadProcessId(hwnd,&pid)!=0 && pid==GetCurrentProcessId() &&
        GetAncestor(hwnd,GA_ROOT)==hwnd && GetWindow(hwnd,GW_OWNER)==nullptr;
}
auto find(HWND hwnd) -> std::shared_ptr<Entry> {
    std::scoped_lock lock(mapLock);
    auto iter=entries.find(hwnd);
    return iter==entries.end() ? nullptr : iter->second;
}
auto find(HWND hwnd,uint64_t token) -> std::shared_ptr<Entry> {
    const auto entry=find(hwnd);
    return entry && entry->generation==token ? entry : nullptr;
}
auto findOrCreate(HWND hwnd) -> std::shared_ptr<Entry> {
    winrt::check_hresult(isLocalOwner(hwnd) && messageId() ? S_OK : E_INVALIDARG);
    std::scoped_lock lock(mapLock);
    if(auto found=entries.find(hwnd); found!=entries.end()) return found->second;
    auto e=std::make_shared<Entry>();
    e->hwnd=hwnd; e->generation=++sequence;
    winrt::check_hresult(e->generation && e->generation<=std::numeric_limits<WPARAM>::max()
        ? S_OK : E_UNEXPECTED);
    entries.emplace(hwnd,e);
    SetLastError(ERROR_SUCCESS);
    e->previous=reinterpret_cast<WNDPROC>(SetWindowLongPtrW(hwnd,GWLP_WNDPROC,reinterpret_cast<LONG_PTR>(&ownerProc)));
    if(!e->previous) {
        const DWORD error=GetLastError();
        entries.erase(hwnd);
        winrt::throw_hresult(error ? HRESULT_FROM_WIN32(error) : E_UNEXPECTED);
    }
    return e;
}

void clearShareData(Entry& e) {
    if(e.shareTimer) { KillTimer(e.hwnd,e.shareTimer); e.shareTimer=0; }
    if(e.shareSession) {
        std::scoped_lock lock(e.shareSession->data->lock);
        e.shareSession->data->payload.reset();
    }
}
HRESULT showShare(Entry& e, const ShareRequest& request) {
    if(e.showingShare || e.closing || !IsWindowVisible(e.hwnd)) return E_ABORT;
    if(!e.shareSession) {
        auto session=std::make_shared<ShareSession>();
        session->start(e.hwnd);
        if(e.closing) return E_ABORT;
        e.shareSession=std::move(session);
    }
    const auto session=e.shareSession;
    auto payload=std::make_unique<SharePayload>();
    payload->title=winrt::hstring{request.title};
    if(request.isLink) payload->uri=Uri(winrt::hstring{request.text});
    else payload->text=winrt::hstring{request.text};
    {
        // The next DataRequested consumes this click's payload exactly once.
        std::scoped_lock lock(session->data->lock);
        if(session->data->payload) return E_PENDING;
        session->data->payload=std::move(payload);
    }
    if(e.shareTimer) KillTimer(e.hwnd,e.shareTimer);
    constexpr UINT shareTimeoutMs=15000;
    e.shareExpires=GetTickCount64()+shareTimeoutMs;
    e.shareTimer=SetTimer(e.hwnd,reinterpret_cast<UINT_PTR>(session.get()),shareTimeoutMs,nullptr);
    if(!e.shareTimer) {
        clearShareData(e);
        return E_FAIL;
    }
    e.showingShare=true;
    const HRESULT hr=session->interop->ShowShareUIForWindow(e.hwnd);
    e.showingShare=false;
    if(FAILED(hr)) clearShareData(e);
    return hr;
}
void publish(Entry& e, State state, HRESULT hr, int32_t stage, BellCaptionLayout l={}) {
    std::scoped_lock lock(e.exchange);
    e.snapshot={static_cast<int32_t>(state),static_cast<int32_t>(hr),stage,l};
}
void unbind(Entry& e, bool destroyed) {
    std::scoped_lock lock(mapLock);
    auto found=entries.find(e.hwnd);
    if(found==entries.end() || found->second.get()!=&e) return;
    if(!destroyed) {
        // A later same-window subclass may still call us. Leave our disabled
        // trampoline in its chain until NCDESTROY; never tear out its proc.
        if(GetWindowLongPtrW(e.hwnd,GWLP_WNDPROC)!=reinterpret_cast<LONG_PTR>(&ownerProc)) return;
        SetLastError(ERROR_SUCCESS);
        if(!SetWindowLongPtrW(e.hwnd,GWLP_WNDPROC,reinterpret_cast<LONG_PTR>(e.previous)) && GetLastError()) return;
    }
    entries.erase(found);
}
BOOL queue(Entry& e, Request r) {
    if(e.pending.fetch_or(r)&r) return TRUE;
    // No pointers or operations encoded by untrusted message arguments.
    // Only a generation and a pre-existing, app-queued request are consumed.
    if(PostMessageW(e.hwnd,messageId(),static_cast<WPARAM>(e.generation),r)) return TRUE;
    e.pending.fetch_and(~static_cast<unsigned>(r));
    return FALSE;
}
void CALLBACK finishDispatcher(HWND,UINT,UINT_PTR id,DWORD) {
    // While our queue shuts down, the original AWT message pump keeps running.
    const auto hr=BellCaptionPollShutdown();
    if(hr!=S_FALSE || ++shutdownTicks>=150) {
        KillTimer(nullptr,id); shutdownTimer=0;
        if(hr==S_FALSE || FAILED(hr))
            OutputDebugStringW(L"Glasmio AppWindow dispatcher shutdown incomplete\n");
    }
}
void drainDispatcher() {
    if(BellCaptionPollShutdown()==S_FALSE && !shutdownTimer) {
        shutdownTicks=0;
        shutdownTimer=SetTimer(nullptr,0,33,&finishDispatcher);
        if(!shutdownTimer) OutputDebugStringW(L"Glasmio AppWindow dispatcher timer unavailable\n");
    }
}
void failure(Entry& e,HRESULT hr,int32_t stage) {
    e.closing=true;
    bell::pointer_input::detach(e.pointerInput);
    if(e.attached) {
        const HRESULT detach=BellCaptionDetach(e.hwnd);
        if(FAILED(detach)) { hr=detach; stage=BELL_ROLLBACK; }
    }
    e.attached=false;
    publish(e,State::Fallback,hr,stage);
    drainDispatcher();
    // Keep a handle to this result until Java reads it and calls close/abandon.
}
void closeEntry(Entry& e,bool destroyed=false) {
    e.closing=true;
    bell::pointer_input::detach(e.pointerInput);
    clearShareData(e);
    e.shareSession.reset();
    const auto hr=e.attached
        ? (destroyed ? BellCaptionReleaseDyingWindow(e.hwnd) : BellCaptionDetach(e.hwnd))
        : S_OK;
    e.attached=false;
    publish(e,State::Closed,hr,FAILED(hr) ? BELL_ROLLBACK : BELL_NONE);
    drainDispatcher();
    if(!destroyed) unbind(e,false);
}
LRESULT CALLBACK ownerProc(HWND hwnd,UINT msg,WPARAM wp,LPARAM lp) {
    const auto e=find(hwnd);
    if(!e) return DefWindowProcW(hwnd,msg,wp,lp);
    const auto forward=[&]{return CallWindowProcW(e->previous,hwnd,msg,wp,lp);};
    if(msg==shareMessageId()) {
        if(wp!=e->generation) return E_ABORT;
        std::shared_ptr<ShareRequest> request;
        {
            std::scoped_lock lock(e->exchange);
            if(!e->shareRequest || e->shareRequest->ticket!=static_cast<uint64_t>(lp)) return E_ABORT;
            request=std::move(e->shareRequest);
        }
        if(e->closing) return E_ABORT;
        HRESULT result;
        try { result=showShare(*e,*request); }
        catch(...) { result=winrt::to_hresult(); }
        request->handled=true;
        return result;
    }
    if(msg==messageId()) {
        if(wp!=e->generation || (lp!=Open && lp!=Layout && lp!=Regions && lp!=Close && lp!=Appearance && lp!=Input)) return 0;
        const auto r=static_cast<unsigned>(lp);
        if(!(e->pending.fetch_and(~r)&r)) return 0;
        if(r==Close) {
            // An SDK attach can synchronously let the owner pump a close. Let
            // the outer attach finish and roll back instead of losing its lease.
            if (!e->opening) closeEntry(*e);
            return 0;
        }
        if(e->closing) return 0;
        try {
            BellCaptionLayout l{};
            if(r==Open) {
                e->opening=true;
                const HRESULT hr=BellCaptionAttach(hwnd,&l);
                e->opening=false;
                if(FAILED(hr)) {
                    if(e->closing) closeEntry(*e,!IsWindow(hwnd));
                    else failure(*e,hr,BellCaptionLastStage());
                } else {
                    e->attached=true;
                    if(find(hwnd).get()!=e.get() || !IsWindow(hwnd)) closeEntry(*e,true);
                    else if(e->closing) closeEntry(*e);
                    else publish(*e,State::Ready,S_OK,BELL_NONE,l);
                }
            } else if(r==Layout && e->attached && !IsIconic(hwnd)) {
                const HRESULT hr=BellCaptionMetrics(hwnd,&l);
                if(FAILED(hr)) failure(*e,hr,BellCaptionLastStage());
                else publish(*e,State::Ready,S_OK,BELL_NONE,l);
            } else if(r==Appearance && e->attached) {
                BellCaptionRefreshAppearance(hwnd,e->captionAppearance.load());
            } else if(r==Input && e->attached) {
                Entry::PointerRequest request;
                { std::scoped_lock lock(e->exchange); request=e->pointerRequest; }
                bell::pointer_input::detach(e->pointerInput);
                if (request.canvas)
                    bell::pointer_input::attach(e->pointerInput,hwnd,request.canvas,e->generation,request.notify);
            } else if(r==Regions && e->attached) {
                std::vector<RECT> drag,pass;
                { std::scoped_lock lock(e->exchange); drag=e->drag; pass=e->pass; }
                const auto hr=BellCaptionUpdate(hwnd,drag.data(),static_cast<uint32_t>(drag.size()),
                                               pass.data(),static_cast<uint32_t>(pass.size()));
                if(FAILED(hr)) failure(*e,hr,BellCaptionLastStage());
            }
        } catch(...) { e->opening=false; failure(*e,E_FAIL,BELL_REGIONS); }
        return 0;
    }
    if(msg==WM_TIMER && e->shareTimer && wp==e->shareTimer) {
        if(GetTickCount64()>=e->shareExpires) clearShareData(*e);
        return 0;
    }
    if(msg==WM_NCDESTROY) {
        closeEntry(*e,true);
        const auto result=forward();
        unbind(*e,true);
        return result;
    }
    // Release before AWT activates another window on the same toolkit thread.
    if (e->pointerInput && ((msg==WM_ACTIVATE && LOWORD(wp)==WA_INACTIVE) ||
                            (msg==WM_ACTIVATEAPP && !wp)))
        e->pointerInput->setForegroundThreadCapability(false);
    if (e->pointerInput && !e->closing && msg==WM_ACTIVATE && LOWORD(wp)!=WA_INACTIVE)
        e->pointerInput->setForegroundThreadCapability(GetForegroundWindow()==hwnd);
    // Observe only. The existing chain still owns wheel, touch, hit tests, and capture.
    const auto pointerSource=e->pointerInput && e->pointerInput->canvas && !e->closing
        ? bell::pointer_input::observe(*e->pointerInput,msg,wp)
        : bell::pointer_input::Source::Unknown;
    const bell::pointer_input::SourceDispatch pointerDispatch(hwnd,pointerSource);
    // No NCCALCSIZE, non-client hit-test, material or caption handling here.
    const auto result=forward();
    if(e->attached && !e->closing) {
        if(e->pointerInput && (msg==WM_SETFOCUS || (msg==WM_ACTIVATE && LOWORD(wp)!=WA_INACTIVE)))
            e->pointerInput->setForegroundThreadCapability(GetForegroundWindow()==hwnd);
        if(msg==WM_SIZE || msg==WM_DPICHANGED || msg==WM_DISPLAYCHANGE) queue(*e,Layout);
        if(msg==WM_THEMECHANGED || msg==WM_SETTINGCHANGE)
            queue(*e,Appearance);
    }
    return result;
}
}
extern "C" __declspec(dllexport) int32_t WINAPI glasmio_appwindow_caption_abi() { return 1; }
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_caption_open(HWND hwnd,uint64_t* token) {
    if(!token) return E_POINTER;
    *token=0;
    try {
        const auto e=findOrCreate(hwnd);
        if(e->closing || e->captionRequested.exchange(true)) return HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS);
        if(!queue(*e,Open)) {
            const auto error=GetLastError();
            e->captionRequested=false;
            return error ? HRESULT_FROM_WIN32(error) : E_ABORT;
        }
        *token=e->generation; return S_OK;
    } catch(...) {return winrt::to_hresult();}
}
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_share(
    HWND hwnd,const wchar_t* title,const wchar_t* text,BOOL isLink) {
    if(!title || !*title || !text || !*text) return E_INVALIDARG;
    try {
        const auto e=findOrCreate(hwnd);
        std::unique_lock call(e->shareCall,std::try_to_lock);
        if(!call.owns_lock() || e->closing) return E_ABORT;
        const auto request=std::make_shared<ShareRequest>();
        request->title=title;
        request->text=text;
        request->isLink=isLink!=FALSE;
        request->ticket=++sequence;
        const UINT message=shareMessageId();
        if(!message || !request->ticket || request->ticket>static_cast<uint64_t>(std::numeric_limits<LPARAM>::max()))
            return E_UNEXPECTED;
        { std::scoped_lock lock(e->exchange); e->shareRequest=request; }
        // Java runs this bounded call off its EDT. The message contains only
        // generations; the text never leaves the process through the message.
        DWORD_PTR result{};
        SetLastError(ERROR_SUCCESS);
        const bool delivered=SendMessageTimeoutW(hwnd,message,static_cast<WPARAM>(e->generation),
                                                 static_cast<LPARAM>(request->ticket),
                                                 SMTO_ABORTIFHUNG|SMTO_BLOCK|SMTO_ERRORONEXIT,1500,&result)!=0;
        const DWORD error=delivered ? ERROR_SUCCESS : GetLastError();
        {
            std::scoped_lock lock(e->exchange);
            if(e->shareRequest==request) e->shareRequest.reset();
        }
        if(delivered && request->handled) return static_cast<HRESULT>(result);
        return error ? HRESULT_FROM_WIN32(error) : E_ABORT;
    } catch(...) {return winrt::to_hresult();}
}
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_caption_snapshot(HWND hwnd,uint64_t token,
                                                                                   Snapshot* out,uint32_t size) {
    if(!out || size!=sizeof(Snapshot)) return E_INVALIDARG;
    const auto e=find(hwnd,token);
    if(!e) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
    std::scoped_lock lock(e->exchange);
    *out=e->snapshot;
    return S_OK;
}
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_caption_configure(HWND hwnd,uint64_t token,
                                        const RECT* drag,uint32_t nd,const RECT* pass,uint32_t np) {
    if(nd>128 || np>128 || (nd && !drag) || (np && !pass)) return E_INVALIDARG;
    const auto e=find(hwnd,token);
    if(!e || e->closing) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
    try {
        std::vector<RECT> d,p;
        if(nd) d.assign(drag,drag+nd);
        if(np) p.assign(pass,pass+np);
        { std::scoped_lock lock(e->exchange); e->drag.swap(d); e->pass.swap(p); }
        return queue(*e,Regions) ? S_OK : HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE);
    } catch(...) {return E_OUTOFMEMORY;}
}
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_caption_appearance(HWND hwnd,uint64_t token,int32_t mode) {
    if(mode < -1 || mode > 1) return E_INVALIDARG;
    const auto e=find(hwnd,token);
    if(!e || e->closing || !e->captionRequested) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
    e->captionAppearance.store(mode);
    return queue(*e,Appearance) ? S_OK : HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE);
}
extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_caption_close(HWND hwnd,uint64_t token) {
    const auto e=find(hwnd,token);
    if(!e) return S_FALSE;
    e->closing=true;
    // If not posted, the app's real NCDESTROY still releases the window state.
    return queue(*e,Close) ? S_OK : HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE);
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_pointer_bind(
    HWND owner, uint64_t token, HWND canvas, bell::pointer_input::Notify notify) {
    const auto e=find(owner,token);
    if (!e || e->closing) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
    if (!!canvas != !!notify) return E_INVALIDARG;
    if (canvas) {
        DWORD pid{};
        const DWORD thread=GetWindowThreadProcessId(canvas,&pid);
        if (!thread || pid!=GetCurrentProcessId() || canvas==owner ||
            GetWindowThreadProcessId(owner,nullptr)!=thread || GetAncestor(canvas,GA_ROOT)!=owner)
            return E_INVALIDARG;
    }
    { std::scoped_lock lock(e->exchange); e->pointerRequest={canvas,notify}; }
    return queue(*e,Input) ? S_OK : HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE);
}
