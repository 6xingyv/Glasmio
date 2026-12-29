// SPDX-License-Identifier: Apache-2.0
#include "../../desktopMain/native/windows/glasmio-caption-geometry.hpp"
#include <array>
#include <cstdint>

struct Rect {
    std::int32_t left, top, right, bottom;
    friend constexpr bool operator==(Rect a, Rect b) {
        return a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom;
    }
};
using native_caption::clientRectWithinFrame;

constexpr Rect outer{-1920, -120, 0, 960};
constexpr Rect nativeClient{-1912, -80, -8, 952};
constexpr Rect noAnswer{1920, 0, 3840, 1080};

// Floating/restored retains the original custom-frame 1 px strip and the
// Win32-computed side/bottom, regardless of stale or missing work-area info.
static_assert(clientRectWithinFrame(outer, nativeClient, false, 8, &noAnswer) ==
    Rect{-1912, -119, -8, 952});
// Missing or disjoint data preserves the existing maximized behavior.
static_assert(clientRectWithinFrame<Rect>(outer, nativeClient, true, 8, nullptr) ==
    Rect{-1912, -112, -8, 952});
static_assert(clientRectWithinFrame(outer, nativeClient, true, 8, &noAnswer) ==
    Rect{-1912, -112, -8, 952});

constexpr bool checkWorkAreas() {
    constexpr Rect monitor{-1920, -120, 0, 960};
    constexpr std::array workAreas{
        Rect{-1872, -120, 0, 960}, Rect{-1920, -72, 0, 960},
        Rect{-1920, -120, -48, 960}, Rect{-1920, -120, 0, 912}, monitor,
    };
    // 1x, 1.5x and 2.5x frame-metric fixtures. Top caption is gone,
    // but the invisible frame remains outside the actual client.
    for (int frame : {8, 12, 20}) {
        const Rect proposed{monitor.left-frame, monitor.top-frame, monitor.right+frame, monitor.bottom+frame};
        const Rect system{monitor.left, monitor.top+3*frame, monitor.right, monitor.bottom};
        for (const auto work : workAreas) {
            if (!(clientRectWithinFrame(proposed, system, true, frame, &work) == work)) return false;
        }
    }
    return true;
}
static_assert(checkWorkAreas());

int main() { return checkWorkAreas() ? 0 : 1; }
