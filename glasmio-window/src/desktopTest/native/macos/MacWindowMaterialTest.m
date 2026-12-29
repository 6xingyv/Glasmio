/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
#import "MacWindowMaterial.h"
#import <QuartzCore/QuartzCore.h>
#import <assert.h>
#import <stdio.h>

int main(void) {
    @autoreleasepool {
        [NSApplication sharedApplication];
        NSWindow *window = [[NSWindow alloc] initWithContentRect:NSMakeRect(120, 120, 420, 270)
                                                      styleMask:NSWindowStyleMaskBorderless
                                                        backing:NSBackingStoreBuffered
                                                          defer:NO];
        window.backgroundColor = NSColor.clearColor;
        window.releasedWhenClosed = NO;
        window.opaque = NO;

        NSView *root = window.contentView;
        root.layer = [CALayer layer];
        root.wantsLayer = YES;
        [root.layer addSublayer:[CAMetalLayer layer]];
        NSView *container = root.superview;
        const NSUInteger count = container.subviews.count;
        const intptr_t token = GlasmioMacInstall(window, YES);
        assert(token > 0);
        assert(window.contentView == root);
        assert(root.subviews.count == 0);
        assert(container.subviews.count == count + 1);
        const NSUInteger rootIndex = [container.subviews indexOfObjectIdenticalTo:root];
        assert(rootIndex != NSNotFound && rootIndex > 0);
        NSVisualEffectView *effect = (NSVisualEffectView *)container.subviews[rootIndex - 1];
        assert([effect isKindOfClass:[NSVisualEffectView class]]);
        assert(effect.blendingMode == NSVisualEffectBlendingModeBehindWindow);
        assert(effect.state == NSVisualEffectStateFollowsWindowActiveState);
        assert([effect.appearance.name isEqualToString:NSAppearanceNameDarkAqua]);
        assert([effect hitTest:NSMakePoint(1, 1)] == nil);
        assert(NSEqualRects(effect.frame, root.frame));
        assert(GlasmioMacInstall(window, NO) == 0);
        [window setContentSize:NSMakeSize(560, 384)];
        [root layoutSubtreeIfNeeded];
        assert(NSEqualRects(effect.frame, root.frame));

        GlasmioMacRemove(token);
        assert(container.subviews.count == count);
        assert(window.contentView == root && !window.isOpaque);
        const intptr_t second = GlasmioMacInstall(window, NO);
        assert(second > 0);
        NSVisualEffectView *light = (NSVisualEffectView *)container.subviews[[container.subviews indexOfObjectIdenticalTo:root] - 1];
        assert([light.appearance.name isEqualToString:NSAppearanceNameAqua]);
        GlasmioMacRemove(second);
        assert(container.subviews.count == count);
        window.opaque = YES;
        assert(GlasmioMacInstall(window, NO) == 0);
        [window close];
        NSWindowStyleMask captionStyle = NSWindowStyleMaskTitled | NSWindowStyleMaskClosable |
            NSWindowStyleMaskMiniaturizable | NSWindowStyleMaskResizable;
        NSWindow *caption = [[NSWindow alloc] initWithContentRect:NSMakeRect(100, 100, 500, 360)
                                                        styleMask:captionStyle
                                                          backing:NSBackingStoreBuffered defer:NO];
        caption.releasedWhenClosed = NO;
        assert(NSIsEmptyRect(GlasmioMacCaptionBounds(caption)));
        caption.styleMask |= NSWindowStyleMaskFullSizeContentView;
        caption.titlebarAppearsTransparent = YES;
        [caption orderFront:nil];
        [caption.contentView.superview layoutSubtreeIfNeeded];
        NSRect geometry = GlasmioMacCaptionBounds(caption);
        assert(!NSIsEmptyRect(geometry));
        assert(NSMinX(geometry) >= 0 && NSMinY(geometry) >= 0);
        const CGFloat scale = caption.backingScaleFactor;
        assert(NSMaxX(geometry) <= NSWidth(caption.contentView.bounds) * scale);
        assert(NSMaxY(geometry) <= NSHeight(caption.contentView.bounds) * scale);
        // AppKit's Zoom/Restore path must still report the visible caption. It
        // is a decorated window; no app code removes or relocates the controls.
        [caption zoom:nil];
        [caption.contentView.superview layoutSubtreeIfNeeded];
        assert(!NSIsEmptyRect(GlasmioMacCaptionBounds(caption)));
        assert((caption.styleMask & NSWindowStyleMaskFullScreen) == 0);
        [caption zoom:nil];
        [caption.contentView.superview layoutSubtreeIfNeeded];
        assert(!NSIsEmptyRect(GlasmioMacCaptionBounds(caption)));
        for (NSUInteger i = NSWindowCloseButton; i <= NSWindowZoomButton; ++i) {
            [caption standardWindowButton:(NSWindowButton)i].hidden = YES;
        }
        assert(NSIsEmptyRect(GlasmioMacCaptionBounds(caption)));
        [caption close];
        puts("PASS macOS AppKit material setup and native caption bounds");
    }
    return 0;
}
