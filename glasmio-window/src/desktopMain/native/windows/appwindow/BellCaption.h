// SPDX-License-Identifier: Apache-2.0
#pragma once
#include <windows.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
#define BELL_CAPTION
enum BellCaptionStage : int32_t {
    BELL_NONE=0, BELL_OWNER=1, BELL_FRAME_STYLE=2, BELL_ALREADY_ATTACHED=3,
    BELL_BOOTSTRAP_PATH=4, BELL_BOOTSTRAP_DLL=5, BELL_BOOTSTRAP_RUNTIME=6,
    BELL_WINRT_APARTMENT=7, BELL_DISPATCHER_QUEUE=8, BELL_WINDOW_ID=9,
    BELL_APP_WINDOW=10, BELL_CUSTOMIZATION=11, BELL_EXTEND=12, BELL_POINTER_SOURCE=13,
    BELL_METRICS=14, BELL_REGIONS=15, BELL_ROLLBACK=16, BELL_NOT_ATTACHED=17,
    BELL_REENTRANT=18, BELL_SHUTDOWN=19
};
struct BellCaptionLayout {
    int32_t dpi, leftPx, rightPx, heightPx, clientWidthPx, clientHeightPx;
};
// V1 exports. All methods other than BellCaptionLastStage require the native HWND owner's thread.
// RECT fields are left, top, right, bottom (exclusive) in physical client pixels.
// Layout and rect pointers point to caller-owned *ordinary* argument buffers only.
BELL_CAPTION HRESULT WINAPI BellCaptionAttach(HWND owner, struct BellCaptionLayout* out);
BELL_CAPTION HRESULT WINAPI BellCaptionMetrics(HWND owner, struct BellCaptionLayout* out);
BELL_CAPTION HRESULT WINAPI BellCaptionUpdate(HWND owner, const RECT* drag, uint32_t dragCount,
                                             const RECT* pass, uint32_t passCount);
BELL_CAPTION HRESULT WINAPI BellCaptionDetach(HWND owner);
BELL_CAPTION HRESULT WINAPI BellCaptionPollShutdown(void);
BELL_CAPTION int32_t WINAPI BellCaptionLastStage(void);
#ifdef __cplusplus
}
HRESULT BellCaptionReleaseDyingWindow(HWND owner);
void BellCaptionRefreshAppearance(HWND owner, int captionAppearance);
#endif
