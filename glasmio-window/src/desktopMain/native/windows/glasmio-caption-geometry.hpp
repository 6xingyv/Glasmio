// SPDX-License-Identifier: Apache-2.0
#pragma once
#include <algorithm>

namespace native_caption {

// Rect uses signed physical coordinates, including negative monitor origins.
// Default Win32 sizing owns the outer window, snap and the restore rectangle.
template<class Rect>
constexpr Rect clientRectWithinFrame(
    Rect proposedWindow, Rect systemClient, bool maximized, int verticalFrame, const Rect* workArea
) {
    using Coordinate = decltype(systemClient.top);
    const auto top = proposedWindow.top + static_cast<Coordinate>(maximized ? verticalFrame : 1);
    systemClient.top = std::min(systemClient.bottom, top);
    if (!maximized || !workArea) return systemClient;

    // The invisible resize frame can overhang the work area. Never use its
    // size as the drawable area or let a custom client paint over an app bar.
    const Rect clipped{
        std::max(systemClient.left, workArea->left),
        std::max(systemClient.top, workArea->top),
        std::min(systemClient.right, workArea->right),
        std::min(systemClient.bottom, workArea->bottom),
    };
    // Keep the default path if the monitor vanished mid-transition or the
    // rectangles are temporarily inconsistent; don't collapse the client.
    return clipped.left < clipped.right && clipped.top < clipped.bottom ? clipped : systemClient;
}

} // namespace native_caption
