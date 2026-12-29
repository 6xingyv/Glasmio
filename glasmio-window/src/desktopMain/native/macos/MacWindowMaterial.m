/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
#import "MacWindowMaterial.h"

@interface GlasmioMacBackdrop : NSVisualEffectView
- (void)followWindow:(NSNotification *)notification;
@end

@implementation GlasmioMacBackdrop
- (void)followWindow:(NSNotification *)notification {
    NSWindow *window = notification.object;
    NSView *content = window.contentView;
    NSView *container = content.superview;
    if (container == nil) return;
    if (self.superview != container) {
        [self removeFromSuperview];
        [container addSubview:self positioned:NSWindowBelow relativeTo:content];
    }
    self.frame = content.frame;
}

- (NSView *)hitTest:(NSPoint)point {
    (void)point;
    return nil;
}
@end

intptr_t GlasmioMacInstall(NSWindow *window, BOOL dark) {
    if (![NSThread isMainThread]) return 0;
    if (@available(macOS 10.14, *)) {
        // The host owns transparency, fullscreen and window decorations. In
        // particular, never replace the contentView expected by the AWT peer.
        if (window == nil || window.isOpaque) return 0;
        NSView *content = window.contentView;
        // On OpenJDK macOS the AWT contentView hosts an externally managed
        // CALayer. AppKit disallows adding NSView children to a layer-hosting
        // view, so insert a sibling BELOW it using public NSView ordering.
        NSView *container = content.superview;
        if (container == nil) return 0;
        for (NSView *child in container.subviews) {
            if ([child isKindOfClass:[GlasmioMacBackdrop class]]) return 0;
        }

        GlasmioMacBackdrop *view = [[GlasmioMacBackdrop alloc] initWithFrame:content.frame];
        view.autoresizingMask = NSViewWidthSizable | NSViewHeightSizable;
        view.blendingMode = NSVisualEffectBlendingModeBehindWindow;
        view.material = NSVisualEffectMaterialUnderWindowBackground;
        view.state = NSVisualEffectStateFollowsWindowActiveState;
        view.appearance = [NSAppearance appearanceNamed:dark ? NSAppearanceNameDarkAqua : NSAppearanceNameAqua];
        view.wantsLayer = YES;
        [container addSubview:view positioned:NSWindowBelow relativeTo:content];
        NSNotificationCenter *events = NSNotificationCenter.defaultCenter;
        for (NSNotificationName name in @[NSWindowDidResizeNotification,
                                          NSWindowDidEnterFullScreenNotification,
                                          NSWindowDidExitFullScreenNotification]) {
            [events addObserver:view selector:@selector(followWindow:) name:name object:window];
        }
        return (intptr_t)(__bridge_retained void *)view;
    }
    return -1;
}

void GlasmioMacRemove(intptr_t token) {
    if (![NSThread isMainThread] || token == 0) return;
    GlasmioMacBackdrop *view = (__bridge_transfer GlasmioMacBackdrop *)(void *)token;
    [NSNotificationCenter.defaultCenter removeObserver:view];
    [view removeFromSuperview];
}

NSRect GlasmioMacCaptionBounds(NSWindow *window) {
    // Native Zoom keeps a decorated window and its caption. Only a genuine
    // fullscreen window (including its transient hover-revealed chrome) uses no
    // in-app exclusion. Do not infer either state from dimensions or screen edges.
    if (![NSThread isMainThread] || window == nil || window.isMiniaturized ||
        (window.styleMask & NSWindowStyleMaskFullScreen) != 0 ||
        (window.styleMask & NSWindowStyleMaskFullSizeContentView) == 0) return NSZeroRect;
    NSView *content = window.contentView;
    if (content == nil) return NSZeroRect;

    NSRect occupied = NSZeroRect;
    const NSWindowButton buttons[] = { NSWindowCloseButton, NSWindowMiniaturizeButton, NSWindowZoomButton };
    for (size_t i = 0; i < sizeof(buttons) / sizeof(buttons[0]); ++i) {
        NSButton *button = [window standardWindowButton:buttons[i]];
        if (button == nil || button.window != window || [button isHiddenOrHasHiddenAncestor] ||
            button.alphaValue == 0) continue;
        NSRect section = NSIntersectionRect(content.bounds, [button convertRect:button.bounds toView:content]);
        if (!NSIsEmptyRect(section)) occupied = NSIsEmptyRect(occupied) ? section : NSUnionRect(occupied, section);
    }
    if (NSIsEmptyRect(occupied)) return NSZeroRect;
    const CGFloat left = NSMinX(occupied) - NSMinX(content.bounds);
    const CGFloat top = content.isFlipped
        ? NSMinY(occupied) - NSMinY(content.bounds)
        : NSMaxY(content.bounds) - NSMaxY(occupied);
    const CGFloat scale = window.backingScaleFactor;
    return NSMakeRect(left * scale, top * scale, NSWidth(occupied) * scale, NSHeight(occupied) * scale);
}
