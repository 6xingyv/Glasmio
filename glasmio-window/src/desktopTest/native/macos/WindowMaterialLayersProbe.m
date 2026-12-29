/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
#import "MacWindowMaterial.h"
#import <Metal/Metal.h>
#import <QuartzCore/QuartzCore.h>
#import <math.h>
#import <stdio.h>

@interface ProbeWindow : NSWindow
@end
@implementation ProbeWindow
- (BOOL)canBecomeKeyWindow { return YES; }
- (BOOL)canBecomeMainWindow { return YES; }
@end

@interface OutsidePattern : NSView
@end
@implementation OutsidePattern
- (void)drawRect:(NSRect)dirtyRect {
    [NSColor.systemOrangeColor setFill];
    NSRectFill(dirtyRect);
    [NSColor.systemPurpleColor setFill];
    for (CGFloat y = 0; y < NSHeight(self.bounds); y += 32.0) {
        NSRectFill(NSIntersectionRect(dirtyRect, NSMakeRect(0, y, NSWidth(self.bounds), 16.0)));
    }
}
@end

@interface MaterialLayersProbe : NSObject
@property(nonatomic, strong) ProbeWindow *window;
@property(nonatomic, strong) NSView *appPlane;
@property(nonatomic, strong) CAMetalLayer *metal;
@property(nonatomic, strong) NSVisualEffectView *top;
@property(nonatomic, strong) NSView *controls;
@property(nonatomic, strong) id<MTLCommandQueue> queue;
@property(nonatomic, strong) id<MTLRenderPipelineState> pipeline;
@property(nonatomic, assign) intptr_t baseToken;
@property(nonatomic, assign) BOOL feathered;
- (BOOL)prepareView;
- (void)layoutAndDraw:(NSNotification *)note;
- (void)toggleBase:(id)sender;
- (void)toggleOverlay:(id)sender;
- (void)toggleApp:(id)sender;
- (void)toggleMask:(id)sender;
- (void)quit:(id)sender;
@end

@implementation MaterialLayersProbe
- (BOOL)prepareView {
    id<MTLDevice> device = MTLCreateSystemDefaultDevice();
    if (device == nil) return NO;
    self.queue = [device newCommandQueue];
    if (self.queue == nil) return NO;
    NSError *error = nil;
    NSString *shader =
        @"#include <metal_stdlib>\n"
        @"using namespace metal;\n"
        @"struct V { float4 pos [[position]]; float2 uv; };\n"
        @"vertex V quad(uint id [[vertex_id]]) {\n"
        @"  float2 uv = float2((id << 1) & 2, id & 2);\n"
        @"  return {float4(uv * 2.0 - 1.0, 0, 1), uv};\n"
        @"}\n"
        @"fragment float4 pattern(V in [[stage_in]]) {\n"
        @"  if (in.uv.x >= 0.52) return float4(0);\n"
        @"  return fmod(floor(in.uv.x * 115.0), 2.0) == 0 ?\n"
        @"      float4(0.10, 0.92, 0.25, 1) : float4(0.02, 0.16, 1.0, 1);\n"
        @"}\n";
    id<MTLLibrary> library = [device newLibraryWithSource:shader options:nil error:&error];
    if (library == nil) {
        NSLog(@"Metal shader compile failed: %@", error);
        return NO;
    }
    MTLRenderPipelineDescriptor *descriptor = [MTLRenderPipelineDescriptor new];
    descriptor.vertexFunction = [library newFunctionWithName:@"quad"];
    descriptor.fragmentFunction = [library newFunctionWithName:@"pattern"];
    descriptor.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
    self.pipeline = [device newRenderPipelineStateWithDescriptor:descriptor error:&error];
    if (self.pipeline == nil) {
        NSLog(@"Metal pipeline failed: %@", error);
        return NO;
    }

    // Recreate the AWT composition relationship with public APIs. This is a
    // native layer-hosting content view, just like OpenJDK's externally hosted layer.
    self.appPlane = self.window.contentView;
    self.appPlane.layer = [CALayer layer];
    self.appPlane.wantsLayer = YES;
    self.metal = [CAMetalLayer layer];
    self.metal.device = device;
    self.metal.pixelFormat = MTLPixelFormatBGRA8Unorm;
    self.metal.opaque = NO;
    [self.appPlane.layer addSublayer:self.metal];
    self.baseToken = GlasmioMacInstall(self.window, NO);
    if (self.baseToken <= 0) return NO;

    NSView *siblings = self.appPlane.superview;
    self.top = [[NSVisualEffectView alloc] initWithFrame:NSZeroRect];
    self.top.wantsLayer = YES;
    self.top.material = NSVisualEffectMaterialPopover;
    self.top.state = NSVisualEffectStateActive;
    self.top.blendingMode = NSVisualEffectBlendingModeWithinWindow;
    [siblings addSubview:self.top positioned:NSWindowAbove relativeTo:self.appPlane];

    self.controls = [[NSView alloc] initWithFrame:NSMakeRect(0, 0, 490, 45)];
    NSArray<NSString *> *titles = @[@"Base", @"In-window", @"App stripes", @"Alpha mask", @"Close"];
    SEL selectors[] = {@selector(toggleBase:), @selector(toggleOverlay:),
        @selector(toggleApp:), @selector(toggleMask:), @selector(quit:)};
    for (NSUInteger i = 0; i < titles.count; ++i) {
        NSButton *button = [NSButton buttonWithTitle:titles[i] target:self action:selectors[i]];
        button.frame = NSMakeRect((CGFloat)i * 96, 8, 94, 30);
        [self.controls addSubview:button];
    }
    [siblings addSubview:self.controls positioned:NSWindowAbove relativeTo:self.top];
    NSNotificationCenter *events = NSNotificationCenter.defaultCenter;
    for (NSNotificationName name in @[NSWindowDidResizeNotification,
                                      NSWindowDidChangeBackingPropertiesNotification]) {
        [events addObserver:self selector:@selector(layoutAndDraw:) name:name object:self.window];
    }
    return YES;
}

- (void)refreshMask {
    if (!self.feathered) {
        self.top.maskImage = nil;
        return;
    }
    NSSize size = self.top.bounds.size;
    if (size.width <= 0 || size.height <= 0) return;
    self.top.maskImage = [NSImage imageWithSize:size flipped:NO drawingHandler:^BOOL(NSRect bounds) {
        NSGradient *gradient = [[NSGradient alloc] initWithStartingColor:NSColor.blackColor
                                                             endingColor:NSColor.clearColor];
        [gradient drawInRect:bounds angle:90.0];
        return YES;
    }];
}

- (void)layoutAndDraw:(NSNotification *)note {
    (void)note;
    const NSRect frame = self.appPlane.frame;
    self.controls.frame = NSMakeRect(NSMinX(frame) + 12, NSMaxY(frame) - 50, 490, 45);
    self.top.frame = NSInsetRect(frame, 44, 86);
    [self refreshMask];
    const CGFloat scale = self.window.backingScaleFactor;
    [CATransaction begin];
    [CATransaction setDisableActions:YES];
    self.metal.frame = self.appPlane.bounds;
    self.metal.contentsScale = scale;
    self.metal.drawableSize = CGSizeMake(ceil(NSWidth(frame) * scale), ceil(NSHeight(frame) * scale));
    [CATransaction commit];

    id<CAMetalDrawable> drawable = [self.metal nextDrawable];
    if (drawable == nil) {
        NSLog(@"No Metal drawable; verification needs a live graphical session.");
        return;
    }
    MTLRenderPassDescriptor *pass = [MTLRenderPassDescriptor renderPassDescriptor];
    pass.colorAttachments[0].texture = drawable.texture;
    pass.colorAttachments[0].loadAction = MTLLoadActionClear;
    pass.colorAttachments[0].storeAction = MTLStoreActionStore;
    pass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 0);
    id<MTLCommandBuffer> buffer = [self.queue commandBuffer];
    id<MTLRenderCommandEncoder> encoder = [buffer renderCommandEncoderWithDescriptor:pass];
    [encoder setRenderPipelineState:self.pipeline];
    [encoder drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
    [encoder endEncoding];
    [buffer presentDrawable:drawable];
    [buffer commit];
}

- (void)toggleBase:(id)sender {
    (void)sender;
    if (self.baseToken > 0) {
        GlasmioMacRemove(self.baseToken);
        self.baseToken = 0;
    } else {
        self.baseToken = GlasmioMacInstall(self.window, NO);
    }
}
- (void)toggleOverlay:(id)sender { (void)sender; self.top.hidden = !self.top.hidden; }
- (void)toggleApp:(id)sender {
    (void)sender;
    self.metal.hidden = !self.metal.hidden;
    if (!self.metal.hidden) [self layoutAndDraw:nil];
}
- (void)toggleMask:(id)sender {
    (void)sender;
    self.feathered = !self.feathered;
    [self refreshMask];
}
- (void)quit:(id)sender {
    (void)sender;
    [NSNotificationCenter.defaultCenter removeObserver:self];
    if (self.baseToken > 0) GlasmioMacRemove(self.baseToken);
    self.baseToken = 0;
    [NSApp stop:nil];
}
@end

int main(void) {
    @autoreleasepool {
        [NSApplication sharedApplication];
        [NSApp setActivationPolicy:NSApplicationActivationPolicyRegular];
        NSWindow *outside = [[NSWindow alloc] initWithContentRect:NSMakeRect(112, 136, 840, 530)
            styleMask:NSWindowStyleMaskTitled backing:NSBackingStoreBuffered defer:NO];
        outside.title = @"Outside window: orange / purple stripes";
        outside.releasedWhenClosed = NO;
        outside.contentView = [[OutsidePattern alloc] initWithFrame:NSZeroRect];
        [outside orderFront:nil];

        MaterialLayersProbe *demo = [MaterialLayersProbe new];
        demo.window = [[ProbeWindow alloc] initWithContentRect:NSMakeRect(150, 168, 680, 430)
            styleMask:NSWindowStyleMaskBorderless backing:NSBackingStoreBuffered defer:NO];
        demo.window.backgroundColor = NSColor.clearColor;
        demo.window.opaque = NO;
        demo.window.movableByWindowBackground = YES;
        demo.window.releasedWhenClosed = NO;
        if (![demo prepareView]) {
            fputs("Could not install NSVisualEffectView or start Metal.\n", stderr);
            return 1;
        }
        [demo.window makeKeyAndOrderFront:nil];
        if (@available(macOS 14, *)) {
            [NSApp activate];
        } else {
            [NSApp activateIgnoringOtherApps:YES];
        }
        [demo layoutAndDraw:nil];
        [NSApp run];
        [demo.window close];
        [outside close];
    }
    return 0;
}
