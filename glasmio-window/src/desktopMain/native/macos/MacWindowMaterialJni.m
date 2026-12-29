/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
#import "MacWindowMaterial.h"
#import <dispatch/dispatch.h>
#import <jni.h>

static void onAppKit(dispatch_block_t block) {
    if ([NSThread isMainThread]) block();
    else dispatch_sync(dispatch_get_main_queue(), block);
}

JNIEXPORT jlong JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_install(
    JNIEnv *env, jobject self, jlong windowHandle, jboolean dark
) {
    (void)env;
    (void)self;
    __block intptr_t token = 0;
    onAppKit(^{
        @autoreleasepool {
            // Resolve by identity in this app's window list. A stale borrowed
            // pointer is never dereferenced. No key/main-window guessing.
            for (NSWindow *window in NSApp.windows) {
                if ((uintptr_t)(__bridge void *)window != (uintptr_t)windowHandle) continue;
                token = GlasmioMacInstall(window, dark == JNI_TRUE);
                break;
            }
        }
    });
    return (jlong)token;
}

JNIEXPORT void JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_remove(
    JNIEnv *env, jobject self, jlong token
) {
    (void)env;
    (void)self;
    onAppKit(^{
        @autoreleasepool {
            GlasmioMacRemove((intptr_t)token);
        }
    });
}

static NSRect sharePickerAnchor(NSWindow *window, NSView *view) {
    // Both values are AppKit points; convert from window to view coordinates.
    // The one-point anchor remains valid with flipped views and on Retina.
    NSRect visible = view.visibleRect;
    NSPoint point = [view convertPoint:window.mouseLocationOutsideOfEventStream fromView:nil];
    NSRect anchor = NSIntersectionRect(visible, NSMakeRect(point.x, point.y, 1, 1));
    if (!NSIsEmptyRect(anchor)) return anchor;
    return NSMakeRect(NSMidX(visible) - 0.5, NSMidY(visible) - 0.5, 1, 1);
}

JNIEXPORT jboolean JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_showSharePicker(
    JNIEnv *env, jobject self, jlong windowHandle, jstring value, jboolean isLink
) {
    (void)self;
    if (windowHandle == 0 || value == NULL) return JNI_FALSE;
    @autoreleasepool {
        const jchar *characters = (*env)->GetStringChars(env, value, NULL);
        if (characters == NULL) return JNI_FALSE;
        jsize length = (*env)->GetStringLength(env, value);
        // JNI modified UTF-8 is not NSString UTF-8; copy UTF-16 directly instead.
        NSString *text = [[NSString alloc] initWithCharacters:(const unichar *)characters
                                                       length:(NSUInteger)length];
        (*env)->ReleaseStringChars(env, value, characters);
        if (text.length == 0) return JNI_FALSE;

        id item = text;
        if (isLink == JNI_TRUE) {
            NSURLComponents *link = [NSURLComponents componentsWithString:text];
            NSString *scheme = link.scheme.lowercaseString;
            if (link.host.length == 0 ||
                (![scheme isEqualToString:@"https"] && ![scheme isEqualToString:@"http"])) return JNI_FALSE;
            item = link.URL;
            if (!item) return JNI_FALSE;
        }
        __block jboolean queued = JNI_FALSE;
        onAppKit(^{
            @autoreleasepool {
                for (NSWindow *window in NSApp.windows) {
                    // Resolve the exact Compose owner without dereferencing a borrowed native handle.
                    if ((uintptr_t)(__bridge void *)window != (uintptr_t)windowHandle) continue;
                    NSView *view = window.contentView;
                    if (!window.isVisible || window.isMiniaturized || !view || NSIsEmptyRect(view.visibleRect)) break;

                    NSRect anchor = sharePickerAnchor(window, view);
                    __weak NSWindow *weakWindow = window;
                    __weak NSView *weakView = view;
                    // AppKit can track its menu in a nested event loop. Do not hold the AWT
                    // event dispatch thread while that runs, and do not retain a closed owner.
                    dispatch_async(dispatch_get_main_queue(), ^{
                        @autoreleasepool {
                            NSWindow *owner = weakWindow;
                            NSView *anchorView = weakView;
                            if (!owner || !owner.isVisible || owner.isMiniaturized ||
                                !anchorView || anchorView.window != owner || owner.contentView != anchorView) return;

                            NSRect visible = anchorView.visibleRect;
                            if (NSIsEmptyRect(visible)) return;
                            NSRect currentAnchor = NSIntersectionRect(anchor, visible);
                            if (NSIsEmptyRect(currentAnchor)) {
                                currentAnchor = NSMakeRect(NSMidX(visible) - 0.5, NSMidY(visible) - 0.5, 1, 1);
                            }
                            NSSharingServicePicker *picker = [[NSSharingServicePicker alloc] initWithItems:@[item]];
                            [picker showRelativeToRect:currentAnchor ofView:anchorView preferredEdge:NSMinYEdge];
                        }
                    });
                    queued = JNI_TRUE;
                    break;
                }
            }
        });
        return queued;
    }
}

@interface GlasmioMacCaptionObserver : NSObject
@property(nonatomic, weak) NSWindow *window;
@property(nonatomic, assign) JavaVM *jvm;
@property(nonatomic, assign) jobject receiver;
@property(nonatomic, assign) jmethodID callback;
@property(nonatomic, assign) BOOL queued;
@property(nonatomic, assign) BOOL hasPublishedBounds;
@property(nonatomic, assign) NSRect publishedBounds;
- (void)windowChanged:(NSNotification *)note;
@end

@implementation GlasmioMacCaptionObserver
- (void)windowChanged:(NSNotification *)note {
    if ([note.name isEqualToString:NSWindowWillCloseNotification]) self.window = nil;
    if (self.queued) return;
    self.queued = YES;
    // Capture geometry after AppKit's synchronous resize/titlebar layout has settled.
    __weak GlasmioMacCaptionObserver *weakObserver = self;
    dispatch_async(dispatch_get_main_queue(), ^{
        GlasmioMacCaptionObserver *observer = weakObserver;
        if (observer == nil || observer.receiver == NULL) return;
        observer.queued = NO;
        NSRect rect = GlasmioMacCaptionBounds(observer.window);
        if (observer.hasPublishedBounds && NSEqualRects(observer.publishedBounds, rect)) return;
        JNIEnv *env = NULL;
        JavaVM *vm = observer.jvm;
        jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
        if (state == JNI_EDETACHED && (*vm)->AttachCurrentThreadAsDaemon(vm, (void **)&env, NULL) != JNI_OK) return;
        if (env == NULL) return;
        (*env)->CallVoidMethod(env, observer.receiver, observer.callback,
            (jdouble)NSMinX(rect), (jdouble)NSMinY(rect), (jdouble)NSMaxX(rect), (jdouble)NSMaxY(rect));
        // An EDT-posting callback cannot propagate an exception into AppKit.
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionDescribe(env);
            (*env)->ExceptionClear(env);
        } else {
            observer.publishedBounds = rect;
            observer.hasPublishedBounds = YES;
        }
        if (state == JNI_EDETACHED) (*vm)->DetachCurrentThread(vm);
    });
}
@end

JNIEXPORT jint JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_captionObserverVersion(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return 1;
}

JNIEXPORT jlong JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_observeCaption(
    JNIEnv *env, jobject self, jlong windowHandle, jobject receiver
) {
    (void)self;
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK) return 0;
    jclass cls = (*env)->GetObjectClass(env, receiver);
    if (cls == NULL) return 0;
    jmethodID method = (*env)->GetMethodID(env, cls, "onBounds", "(DDDD)V");
    (*env)->DeleteLocalRef(env, cls);
    if (method == NULL) return 0;
    jobject retained = (*env)->NewGlobalRef(env, receiver);
    if (retained == NULL) return 0;
    __block intptr_t token = 0;
    onAppKit(^{
        @autoreleasepool {
            for (NSWindow *window in NSApp.windows) {
                if ((uintptr_t)(__bridge void *)window != (uintptr_t)windowHandle) continue;
                GlasmioMacCaptionObserver *observer = [GlasmioMacCaptionObserver new];
                observer.window = window;
                observer.jvm = vm;
                observer.receiver = retained;
                observer.callback = method;
                NSNotificationCenter *events = NSNotificationCenter.defaultCenter;
                for (NSNotificationName name in @[NSWindowDidResizeNotification,
                                                  // Zoom may move as well as resize. Re-read the
                                                  // final native layout rather than inventing a new inset.
                                                  NSWindowDidMoveNotification,
                                                  NSWindowDidEndLiveResizeNotification,
                                                  NSWindowDidChangeScreenNotification,
                                                  NSWindowDidChangeBackingPropertiesNotification,
                                                  NSWindowDidBecomeKeyNotification,
                                                  NSWindowDidResignKeyNotification,
                                                  NSWindowDidMiniaturizeNotification,
                                                  NSWindowDidDeminiaturizeNotification,
                                                  NSWindowWillEnterFullScreenNotification,
                                                  NSWindowDidEnterFullScreenNotification,
                                                  NSWindowWillExitFullScreenNotification,
                                                  NSWindowDidExitFullScreenNotification,
                                                  NSWindowWillCloseNotification]) {
                    [events addObserver:observer selector:@selector(windowChanged:) name:name object:window];
                }
                token = (intptr_t)(__bridge_retained void *)observer;
                [observer windowChanged:nil];
                break;
            }
        }
    });
    if (token == 0) (*env)->DeleteGlobalRef(env, retained);
    return (jlong)token;
}

JNIEXPORT void JNICALL
Java_io_github_neoruaa_glasmio_window_MacWindowMaterialBridge_removeCaptionObserver(
    JNIEnv *env, jobject self, jlong token
) {
    (void)self;
    if (token == 0) return;
    __block jobject retained = NULL;
    onAppKit(^{
        @autoreleasepool {
            GlasmioMacCaptionObserver *observer = (__bridge_transfer GlasmioMacCaptionObserver *)(void *)(intptr_t)token;
            retained = observer.receiver;
            observer.receiver = NULL;
            [NSNotificationCenter.defaultCenter removeObserver:observer];
        }
    });
    if (retained != NULL) (*env)->DeleteGlobalRef(env, retained);
}
