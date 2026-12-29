// SPDX-License-Identifier: Apache-2.0
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <shobjidl.h>
#include <systemmediatransportcontrolsinterop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Storage.Streams.h>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>

using namespace winrt;
using namespace winrt::Windows::Media;
using namespace winrt::Windows::Storage::Streams;

namespace {
constexpr uint32_t maxArtworkBytes = 4 * 1024 * 1024;
constexpr int64_t maxMilliseconds = 0x7fffffffffffffffLL / 10000;
enum class Command : int32_t { Play=1, Pause=2, Next=3, Previous=4, Seek=5, Stop=6 };
using Notify = void(WINAPI*)(uint64_t token, uint64_t revision, int32_t command, int64_t positionMs);

struct Apartment {
    Apartment() { init_apartment(apartment_type::multi_threaded); }
    ~Apartment() { uninit_apartment(); }
};

struct Relay {
    const uint64_t token;
    const Notify notify;
    std::atomic<uint64_t> revision{};
    std::atomic<bool> canSeek=false;
    Relay(uint64_t token, Notify notify) : token(token), notify(notify) {}
    void post(Command command, int64_t position=0) const {
        const auto current=revision.load();
        if (current && (command!=Command::Seek || canSeek.load()))
            notify(token,current,static_cast<int32_t>(command),position);
    }
};

struct Session {
    Apartment apartment; // lifetime and all API mutations on one JVM worker thread
    DWORD thread=GetCurrentThreadId();
    SystemMediaTransportControls controls{nullptr};
    SystemMediaTransportControls::ButtonPressed_revoker buttons;
    SystemMediaTransportControls::PlaybackPositionChangeRequested_revoker seek;
    InMemoryRandomAccessStream artwork{nullptr};
    std::shared_ptr<Relay> relay;
    uint64_t revision=0;
    bool enabled=false;

    Session(HWND owner,uint64_t token,Notify notify) : relay(std::make_shared<Relay>(token,notify)) {
        auto factory=get_activation_factory<SystemMediaTransportControls,ISystemMediaTransportControlsInterop>();
        check_hresult(factory->GetForWindow(owner,guid_of<ISystemMediaTransportControls>(),put_abi(controls)));
        controls.IsEnabled(false);
        std::weak_ptr<Relay> weak=relay;
        buttons=controls.ButtonPressed(auto_revoke,[weak](auto const&,auto const& args) {
            if (auto sink=weak.lock()) {
                switch (args.Button()) {
                    case SystemMediaTransportControlsButton::Play: sink->post(Command::Play); break;
                    case SystemMediaTransportControlsButton::Pause: sink->post(Command::Pause); break;
                    case SystemMediaTransportControlsButton::Next: sink->post(Command::Next); break;
                    case SystemMediaTransportControlsButton::Previous: sink->post(Command::Previous); break;
                    case SystemMediaTransportControlsButton::Stop: sink->post(Command::Stop); break;
                    default: break;
                }
            }
        });
        // The desktop interop is available on Windows 10; the timeline extension
        // is optional on older runtimes. Keep the transport buttons on failure.
        try {
            seek=controls.PlaybackPositionChangeRequested(auto_revoke,[weak](auto const&,auto const& args) {
                if (auto sink=weak.lock())
                    sink->post(Command::Seek,std::chrono::duration_cast<std::chrono::milliseconds>(
                        args.RequestedPlaybackPosition()).count());
            });
        } catch (hresult_error const&) {}
    }

    void clear() {
        relay->revision=0;
        relay->canSeek=false;
        revision=0;
        if (!enabled) return;
        enabled=false;
        controls.IsEnabled(false);
        controls.PlaybackStatus(MediaPlaybackStatus::Closed);
        auto updater=controls.DisplayUpdater();
        updater.ClearAll();
        updater.Update();
        artwork=nullptr;
    }

    ~Session() {
        relay->revision=0;
        try { buttons.revoke(); } catch (...) {}
        try { seek.revoke(); } catch (...) {}
        try { clear(); } catch (...) {}
    }
};

Session& checked(void* handle) {
    if (!handle) throw hresult_invalid_argument();
    auto& session=*static_cast<Session*>(handle);
    if (session.thread!=GetCurrentThreadId()) throw hresult_error(RPC_E_WRONG_THREAD);
    return session;
}

MediaPlaybackStatus playbackStatus(int32_t status) {
    switch(status) {
        case 1: return MediaPlaybackStatus::Changing;
        case 2: return MediaPlaybackStatus::Playing;
        case 3: return MediaPlaybackStatus::Paused;
        default: throw hresult_invalid_argument();
    }
}

void publishTimeline(Session& session,int64_t duration,int64_t position,bool canSeek) {
    try {
        SystemMediaTransportControlsTimelineProperties timeline;
        const auto end=std::chrono::milliseconds(duration);
        const auto current=std::chrono::milliseconds(position);
        timeline.StartTime(std::chrono::milliseconds(0));
        timeline.EndTime(end);
        timeline.Position(current);
        timeline.MinSeekTime(canSeek ? std::chrono::milliseconds(0) : current);
        timeline.MaxSeekTime(canSeek ? end : current);
        session.controls.UpdateTimelineProperties(timeline);
        session.relay->canSeek=canSeek;
    } catch (hresult_error const&) { session.relay->canSeek=false; }
}
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_smtc_identify() {
    PWSTR existing=nullptr;
    if (SUCCEEDED(GetCurrentProcessExplicitAppUserModelID(&existing)) && existing) {
        CoTaskMemFree(existing);
        return S_FALSE;
    }
    // Scope the shell identity to this Bell process. A packaged identity wins.
    return SetCurrentProcessExplicitAppUserModelID(L"MochaRealm.Bell.Desktop");
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_smtc_open(
    HWND owner,uint64_t token,Notify notify,void** output) {
    if (!output) return E_POINTER;
    *output=nullptr;
    DWORD pid=0;
    if (!token || !notify || !owner || GetAncestor(owner,GA_ROOT)!=owner ||
        !GetWindowThreadProcessId(owner,&pid) || pid!=GetCurrentProcessId()) return E_INVALIDARG;
    try {
        *output=new Session(owner,token,notify);
        return S_OK;
    } catch (...) { return to_hresult(); }
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_smtc_update(
    void* handle,uint64_t revision,int32_t status,int64_t position,int64_t duration,int32_t canSeek,
    wchar_t const* title,wchar_t const* artist,wchar_t const* album) {
    try {
        auto& session=checked(handle);
        if (!revision || !status) {
            session.clear();
            return S_OK;
        }
        if (!title || !artist || !album || position<0 || duration<0 || duration>maxMilliseconds || position>duration)
            return E_INVALIDARG;
        const auto next=playbackStatus(status);
        if (session.revision!=revision) {
            session.relay->revision=0;
            session.relay->canSeek=false;
            auto updater=session.controls.DisplayUpdater();
            updater.ClearAll();
            updater.Type(MediaPlaybackType::Music);
            auto info=updater.MusicProperties();
            info.Title(title);
            info.Artist(artist);
            info.AlbumTitle(album);
            updater.Update();
            session.artwork=nullptr;
            session.revision=revision;
        }
        session.controls.PlaybackStatus(next);
        publishTimeline(session,duration,position,canSeek && duration>0);
        if (!session.enabled) {
            session.controls.IsPlayEnabled(true);
            session.controls.IsPauseEnabled(true);
            session.controls.IsNextEnabled(true);
            session.controls.IsPreviousEnabled(true);
            session.controls.IsStopEnabled(true);
            session.controls.IsEnabled(true);
            session.enabled=true;
        }
        session.relay->revision=revision;
        return S_OK;
    } catch (...) { return to_hresult(); }
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_smtc_artwork(
    void* handle,uint64_t revision,const uint8_t* bytes,uint32_t length) {
    try {
        auto& session=checked(handle);
        if (!bytes || !length || length>maxArtworkBytes) return E_INVALIDARG;
        if (!session.enabled || !revision || session.revision!=revision) return S_FALSE;
        InMemoryRandomAccessStream stream;
        DataWriter writer(stream);
        writer.WriteBytes(array_view<const uint8_t>{bytes,bytes+length});
        if (writer.StoreAsync().get()!=length) return E_FAIL;
        writer.DetachStream();
        stream.Seek(0);
        auto updater=session.controls.DisplayUpdater();
        updater.Thumbnail(RandomAccessStreamReference::CreateFromStream(stream));
        updater.Update();
        session.artwork=std::move(stream);
        return S_OK;
    } catch (...) { return to_hresult(); }
}

extern "C" __declspec(dllexport) HRESULT WINAPI glasmio_appwindow_smtc_close(void* handle) {
    try {
        delete &checked(handle);
        return S_OK;
    } catch (...) { return to_hresult(); }
}
