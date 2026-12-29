/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
#import <AppKit/AppKit.h>
#import <stdint.h>

// Main-thread only. A successful token owns exactly one installed view.
intptr_t GlasmioMacInstall(NSWindow *window, BOOL dark);
void GlasmioMacRemove(intptr_t token);

// Query in this window's backing pixels, with a top-left origin. NSZeroRect
// indicates that the system caption does not intersect the client content.
NSRect GlasmioMacCaptionBounds(NSWindow *window);
