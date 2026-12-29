# Windows desktop owned presentations

Glasmio's menus, message context menus, anchored popovers and tooltips, alerts,
and modal sheets use an owned AWT dialog on Windows. Only the child draws via a
ComposePanel configured with SwingGraphics. The main window's Skiko backend
and system material are not changed. Other JVM platforms and Android delegate
to the original Compose Popup/Dialog APIs.

The overlay follows the owner's client bounds. Popup graphics remain clipped
to that client area even when their positioning policy permits an offset at
the edge. An opaque shape fallback can also clip paint beyond its content
rectangle, such as overshoot or some shadows. If per-pixel translucency is
supported, the child and Swing surface clear to transparent. On Windows
devices without that support the owned child remains opaque; anchored menus
use an available AWT hit/paint mask, while full-client sheets may have an
opaque background. If neither translucency nor a native shape is available,
anchored presentations do not open an opaque full-client peer; interactive
controls receive their normal dismissal callback and passive tips stay hidden. It doesn't sample or copy system compositor/desktop pixels.

Dismissal and native teardown are posted to a subsequent AWT event turn.
Owner closure disables pending popup input immediately, and listeners and peer
resources are released exactly once. Escape is handled only after the focused
Compose subtree declines it. Passive tips do not request focus; focusable
children only return saved owner focus if the owner remains active and no other
component has acquired focus.

`-Dglasmio.windows.ownedPresentation.trace=true` logs child attachment,
ownership, opacity, renderer and disposal without recording titles or content.
`-Dglasmio.windows.ownedPresentation=false` is a diagnostic rollback for
Glasmio wrappers only: with `compose.layers.type=WINDOW` it restores the old
transparent native Compose child, known to crash stock Compose 1.12.2/Skiko
0.150.2 with Direct3D on a Windows 11 test machine at 250% scale. The property
does not change the process-wide mode or switch the main window's renderer.

The smoke task uses normal Compose application exit, not synchronous peer
disposal from a composition callback. On Windows, from a temporary test
checkout, run each of `menu`, `popover`, `alert`, and `sheet` in independent
processes with no Bell profile. No earlier diagnostic patch is needed:

```powershell
.\gradlew.bat -p desktop :glasmio-ui:windowsOwnedPresentationSmoke "-Pglasmio.windowsSmokeKind=menu"
```

Each case opens the real Glasmio control, checks that its content draws inside
an owned child, dismisses it, then reopens it to verify owner teardown. It
does not inject mouse or keyboard input, capture the screen, or assert visual
fidelity or physical pixel visibility.

Maximized Windows owners keep the child aligned with the measured client
rectangle. Ordinary anchored content is also limited to the intersection of
that client with the current display work area, accounting for the taskbar and
negative monitor origins in AWT screen units before converting to local
Compose pixels. Normal and restored windows return to the original position
policy. A window-wide presentation remains in the owner's full client
coordinate space. These placement regressions are checked without a real HWND;
that is not a physical multi-monitor/maximize test.
