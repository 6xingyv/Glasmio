// SPDX-License-Identifier: Apache-2.0
#pragma once

// Window-owner-thread observer for the app's own heavyweight Compose canvas.
// Captures modality before AWT loses it. It never diverts a gesture or supplies
// a synthetic mouse event. Clients must keep the listener rooted for the life
// of the attachment; the library never calls across the window's own process.
#include <windows.h>
#include <commctrl.h>
#include <array>
#include <cstdint>
#include <memory>
#include <new>

#ifdef _MSC_VER
#pragma comment(lib, "comctl32.lib")
#endif

namespace bell::pointer_input {
enum class Source : int32_t { Unknown=0, Mouse=1, Touch=2, Touchpad=3, Pen=4 };
using Notify = void(WINAPI*)(HWND owner, HWND canvas, uint64_t token, int32_t source);

struct Api {
    using CapableWindow = BOOL(WINAPI*)(HWND, BOOL);
    using CapableThread = BOOL(WINAPI*)(BOOL);
    using MessageSource = BOOL(WINAPI*)(INPUT_MESSAGE_SOURCE*);
    using PointerType = BOOL(WINAPI*)(UINT32, POINTER_INPUT_TYPE*);
    CapableWindow capableWindow = nullptr;
    CapableThread capableThread = nullptr;
    MessageSource messageSource = nullptr;
    MessageSource sentMessageSource = nullptr;
    PointerType pointerType = nullptr;
    Api() {
        auto user = GetModuleHandleW(L"user32.dll");
        if (!user) return;
        capableWindow = reinterpret_cast<CapableWindow>(
            GetProcAddress(user, "RegisterTouchpadCapableWindow"));
        capableThread = reinterpret_cast<CapableThread>(
            GetProcAddress(user, "RegisterTouchpadCapableThread"));
        messageSource = reinterpret_cast<MessageSource>(
            GetProcAddress(user, "GetCurrentInputMessageSource"));
        sentMessageSource = reinterpret_cast<MessageSource>(GetProcAddress(user, "GetCIMSSM"));
        pointerType = reinterpret_cast<PointerType>(GetProcAddress(user, "GetPointerType"));
    }
};
inline const Api& api() { static const Api result; return result; }

// The public ABI stores these device IDs in INPUT_MESSAGE_SOURCE.deviceType.
// Separate declaration for compatibility with headers that predate touchpads.
constexpr int deviceMouse=0x2, deviceTouch=0x4, devicePen=0x8, deviceTouchpad=0x10;
constexpr int pointerTouchpad=5; // PT_TOUCHPAD
constexpr UINT dmPointerHitTest=0x0250; // DM_POINTERHITTEST in recent SDK headers

inline Source sourceForDevice(int type) noexcept {
    switch(type) {
        case deviceMouse: return Source::Mouse;
        case deviceTouch: return Source::Touch;
        case devicePen: return Source::Pen;
        case deviceTouchpad: return Source::Touchpad;
        default: return Source::Unknown;
    }
}

inline Source pointerSource(WPARAM wParam) noexcept {
    const auto& a=api();
    POINTER_INPUT_TYPE type{};
    if (!a.pointerType || !a.pointerType(static_cast<UINT32>(LOWORD(wParam)), &type))
        return Source::Unknown;
    if (static_cast<int>(type)==pointerTouchpad) return Source::Touchpad;
    if (type==PT_TOUCH) return Source::Touch;
    if (type==PT_PEN) return Source::Pen;
    if (type==PT_MOUSE) return Source::Mouse;
    return Source::Unknown;
}

struct State {
    HWND owner;
    HWND canvas;
    uint64_t token;
    Notify notify;
    Source observed=Source::Unknown;
    DWORD nonMouseMessageTime=0;
    bool hasNonMouseMessageTime=false;
    bool canvasSubclassed=false;
    bool canvasRegistered=false;
    bool ownerRegistered=false;
    bool threadAttempted=false;
    bool threadRegistered=false;
    // Owner-thread only. Store pointer IDs, not positions or input data.
    std::array<UINT32,16> touchpadContacts{};

    bool setTouchpadContact(UINT32 id, bool active) noexcept {
        if (!id) return false;
        UINT32* freeSlot=nullptr;
        for (auto& contact: touchpadContacts) {
            if (contact==id) {
                if (!active) contact=0;
                return true;
            }
            if (!contact && !freeSlot) freeSlot=&contact;
        }
        if (active && freeSlot) *freeSlot=id;
        return false;
    }

    bool touchpadContactActive() const noexcept {
        for (const auto contact: touchpadContacts) {
            if (contact) return true;
        }
        return false;
    }

    // This AWT native thread can also host application dialogs. Only opt in
    // while this exact top-level is in the foreground and its canvas observer
    // is attached, not for the lifetime of the toolkit or process.
    void setForegroundThreadCapability(bool active) noexcept {
        const auto& a=api();
        if (active && canvasSubclassed) {
            if (!threadAttempted && a.capableThread) {
                threadAttempted=true;
                threadRegistered=a.capableThread(TRUE)!=FALSE;
            }
        } else {
            touchpadContacts.fill(0);
            hasNonMouseMessageTime=false;
            if (threadAttempted) {
                if (threadRegistered) a.capableThread(FALSE);
                threadRegistered=false;
                threadAttempted=false;
            }
        }
    }

    void notifyChange(Source next) {
        if (observed == next) return;
        observed = next;
        if (notify) notify(owner, canvas, token, static_cast<int32_t>(next));
    }
};
inline Source compatibilitySource() noexcept {
    const auto& a=api();
    // Win32 also tags promoted touch/pen messages using the tablet signature.
    // This metadata survives some paths that cannot identify a sent message.
    const auto extra=static_cast<uint32_t>(GetMessageExtraInfo());
    if ((extra&0xffffff00u)==0xff515700u)
        return extra&0x80u ? Source::Touch : Source::Pen;
    if (!a.messageSource) return Source::Unknown;

    // The active owner already holds the thread registration before input
    // reaches this procedure. Do not toggle capability around each query.
    INPUT_MESSAGE_SOURCE raw{};
    const bool queried=a.messageSource(&raw)!=FALSE;
    auto message=queried ? raw : INPUT_MESSAGE_SOURCE{};
    // DefWindowProc can send wheel onward to the parent. Use the optional
    // documented sent-message query only for an explicitly unavailable source.
    if (queried && raw.deviceType==IMDT_UNAVAILABLE && a.sentMessageSource) {
        INPUT_MESSAGE_SOURCE sent{};
        if (a.sentMessageSource(&sent)) message=sent;
    }
    const auto source=sourceForDevice(static_cast<int>(message.deviceType));
    // AWT compatibility moves and wheels alone are not evidence of a mouse.
    return source==Source::Mouse && message.originId!=IMO_HARDWARE ? Source::Unknown : source;
}

inline bool pointerInput(UINT message) noexcept {
    switch(message) {
        case WM_POINTERDOWN: case WM_POINTERUPDATE: case WM_POINTERUP:
        case WM_POINTERENTER: case WM_POINTERLEAVE: case WM_POINTERCAPTURECHANGED:
        case WM_POINTERWHEEL: case WM_POINTERHWHEEL:
            return true;
        default: return false;
    }
}

// Observe before forwarding. A compatibility event dispatched synchronously by
// DefWindowProc must not replace the originating non-mouse input in this owner.
inline thread_local HWND forwardingNonMouseOwner=nullptr;
class SourceDispatch {
    HWND previous=forwardingNonMouseOwner;
public:
    SourceDispatch(HWND owner,Source source) noexcept {
        if (source==Source::Touch || source==Source::Touchpad || source==Source::Pen)
            forwardingNonMouseOwner=owner;
    }
    ~SourceDispatch() { forwardingNonMouseOwner=previous; }
    SourceDispatch(const SourceDispatch&)=delete;
    SourceDispatch& operator=(const SourceDispatch&)=delete;
};

inline Source observe(State& state, UINT message, WPARAM wp) {
    const bool pointer=pointerInput(message);
    const bool mouse=message==WM_MOUSEMOVE || message==WM_MOUSEWHEEL || message==WM_MOUSEHWHEEL ||
        message==WM_LBUTTONDOWN || message==WM_RBUTTONDOWN || message==WM_MBUTTONDOWN ||
        message==WM_XBUTTONDOWN;
    if (!pointer && !mouse && message!=WM_TOUCH && message!=dmPointerHitTest)
        return Source::Unknown;

    // Don't classify background/inactive-window scroll. Activation owns the
    // lease; this check also handles a peer becoming ready after activation.
    const bool foreground=GetForegroundWindow()==state.owner;
    state.setForegroundThreadCapability(foreground);
    if (!foreground) return Source::Unknown;

    Source source=Source::Unknown;
    if (message==dmPointerHitTest) {
        // Chromium and Firefox resolve this early Direct Manipulation message
        // using GetPointerType. Use only an affirmative PT_TOUCHPAD result.
        // Never claim the contact or install a custom Direct Manipulation path.
        if (pointerSource(wp)==Source::Touchpad) source=Source::Touchpad;
    } else if (pointer) {
        const auto id=static_cast<UINT32>(GET_POINTERID_WPARAM(wp));
        const bool terminal=message==WM_POINTERUP || message==WM_POINTERLEAVE ||
            message==WM_POINTERCAPTURECHANGED || IS_POINTER_CANCELED_WPARAM(wp) ||
            (message==WM_POINTERUPDATE && !IS_POINTER_INCONTACT_WPARAM(wp));
        // Capture-change can arrive after Windows retires the pointer and its
        // type lookup is no longer valid. A tracked contact still ends here.
        if (terminal && state.setTouchpadContact(id,false)) {
            source=Source::Touchpad;
        } else if (message!=WM_POINTERLEAVE && message!=WM_POINTERCAPTURECHANGED) {
            source=pointerSource(wp);
            if (source==Source::Mouse) source=compatibilitySource();
            if (source==Source::Touchpad && !terminal &&
                (message==WM_POINTERDOWN || (message==WM_POINTERUPDATE && IS_POINTER_INCONTACT_WPARAM(wp))))
                state.setTouchpadContact(id,true);
        }
    } else if (message==WM_TOUCH) {
        source=Source::Touch;
    } else if (mouse) {
        source=compatibilitySource();
    }

    const auto time=static_cast<DWORD>(GetMessageTime());
    if (source==Source::Unknown) {
        // The previously observed device is not provenance for this new hover.
        // Keep a confirmed gesture, same-message promotion and all drags masked;
        // otherwise an unlabelled *new* hover retires a historical NonMouse.
        // This does not label an unidentifiable touchpad cursor as hardware Mouse.
        constexpr WPARAM buttons=MK_LBUTTON|MK_RBUTTON|MK_MBUTTON|MK_XBUTTON1|MK_XBUTTON2;
        if (message==WM_MOUSEMOVE && (wp&buttons)==0 &&
            state.observed!=Source::Unknown && state.observed!=Source::Mouse &&
            !state.touchpadContactActive() && forwardingNonMouseOwner!=state.owner &&
            (!state.hasNonMouseMessageTime || state.nonMouseMessageTime!=time)) {
            state.hasNonMouseMessageTime=false;
            state.notifyChange(Source::Unknown);
        }
        return source;
    }
    if (source==Source::Mouse) {
        if (forwardingNonMouseOwner==state.owner ||
            (!state.threadRegistered && state.hasNonMouseMessageTime && state.nonMouseMessageTime==time))
            return Source::Unknown;
        state.hasNonMouseMessageTime=false;
    } else {
        state.nonMouseMessageTime=time;
        state.hasNonMouseMessageTime=true;
    }
    // Focus/cancel never invent a new physical source. The geometric hover
    // consumer processes exit independently. A genuine mouse wheel is allowed.
    state.notifyChange(source);
    return source;
}

inline LRESULT CALLBACK canvasProc(HWND canvas, UINT message, WPARAM wp, LPARAM lp,
                                  UINT_PTR id, DWORD_PTR tagged) {
    auto* state=reinterpret_cast<State*>(tagged);
    if (message==WM_NCDESTROY) {
        // Peer teardown is not input; the next peer retains this window mode.
        state->setForegroundThreadCapability(false);
        state->canvas=nullptr;
        state->canvasSubclassed=false;
        state->canvasRegistered=false;
        RemoveWindowSubclass(canvas, &canvasProc, id);
        return DefSubclassProc(canvas, message, wp, lp);
    }
    const SourceDispatch dispatch(state->owner,observe(*state,message,wp));
    return DefSubclassProc(canvas, message, wp, lp);
}

inline bool ownsCanvas(HWND owner, HWND canvas) noexcept {
    DWORD pid{};
    const DWORD thread=GetWindowThreadProcessId(canvas,&pid);
    return owner && canvas && owner!=canvas && thread==GetCurrentThreadId() &&
        pid==GetCurrentProcessId() && GetAncestor(canvas, GA_ROOT)==owner;
}

inline bool attach(std::unique_ptr<State>& entry, HWND owner, HWND canvas,
                   uint64_t token, Notify notify) noexcept {
    if (entry || !notify || !ownsCanvas(owner,canvas)) return false;
    auto self=std::unique_ptr<State>(new(std::nothrow) State{owner,canvas,token,notify});
    if (!self) return false;
    self->canvasSubclassed=SetWindowSubclass(canvas,&canvasProc,
        reinterpret_cast<UINT_PTR>(self.get()), reinterpret_cast<DWORD_PTR>(self.get()))!=FALSE;
    const auto& a=api();
    if (a.capableWindow) {
        if (self->canvasSubclassed) self->canvasRegistered=a.capableWindow(canvas,TRUE)!=FALSE;
        // The owner procedure is already installed by the existing AppWindow
        // lease. Windows routes horizontal wheels to this active owner.
        self->ownerRegistered=a.capableWindow(owner,TRUE)!=FALSE;
    }
    self->setForegroundThreadCapability(GetForegroundWindow()==owner);
    // If the optional child subclass failed, use the real owner observer
    // instead of silently treating the accepted bind request as an active child.
    entry=std::move(self);
    // JNA's bind result only says the request was queued. Publish an initial
    // value on the owner thread after the actual canvas/owner observer is ready.
    notify(owner, canvas, token, static_cast<int32_t>(entry->observed));
    return true;
}

inline void detach(std::unique_ptr<State>& entry) noexcept {
    if (!entry) return;
    entry->setForegroundThreadCapability(false);
    if (HWND canvas=entry->canvas) {
        if (entry->canvasRegistered) api().capableWindow(canvas,FALSE);
        if (entry->canvasSubclassed)
            RemoveWindowSubclass(canvas,&canvasProc,reinterpret_cast<UINT_PTR>(entry.get()));
    }
    if (entry->ownerRegistered) api().capableWindow(entry->owner,FALSE);
    entry.reset();
}
}
