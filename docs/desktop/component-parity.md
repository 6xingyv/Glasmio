# Desktop interaction parity (base 4348e53)

Android sources and touch physics are unchanged. This pass distinguishes a
desktop interaction difference (keyboard, pointer, native text menus) from a
missing disabled state.

| Component | Android / Desktop comparison |
| --- | --- |
| Glass text and icon buttons | Both use the shared button palette and prominent → regular fallback. A custom-color label, packed icon, or drawing can ignore the palette. Desktop now dims only the foreground, not the live glass face, cancels existing press feedback and exposes a disabled button without an activation action. |
| Alert actions and menu rows | Alert actions already reduce the capsule fill and label color; menu rows already use foreground alpha and disable selection. Cascading menu header actions now also dim disabled labels/icons and publish disabled semantics; transiently noninteractive submenu animations do not dim enabled actions. |
| Switch / slider / segmented control | Existing Android-compatible input gate and inactive opacity are preserved. Desktop adds keyboard equivalents for switch and slider, with focus removed when disabled. A menu switch disables its own input when the menu does not accept interaction. |
| Text field | Both already pass disabled/read-only through to Foundation. Desktop now dims the field including caller decoration when disabled; read-only is still selectable. Desktop retains native mouse context menus and the existing selection/IME lifecycle. |
| Preference / option / detail rows | Same shared row layout and inactivity alpha, disabled pointer contract and selection. No source fork for ordinary preferences; native text entry is host-specific. |
| Tabs / navigation / progress | Selection and hierarchy remain as in the current port; decorative or preview layers are not interactive. Progress itself is display-only and has no generic disabled style in this API. Pixel parity of full navigation/pressed/tinted transitions on Windows is not established by this pass. |
| Scrollable pages | Desktop wheel/trackpad inputs may leave a translated layer without a release event. Idle non-touch spring settling preserves consumed scroll position and leaves the real touch release path intact. The existing shape/viewport clip still applies. |

The disabled regression uses a real Compose/Skia scene, toggles a button with
explicit artwork, and checks its pixels, mouse and keyboard activation,
focus, and disabled semantics. Overscroll tests exercise wheel movement to
the edge, the idle spring after momentum, rounded clipping, and a touch
takeover. These are JVM tests, not a visual comparison on an Android or
Windows device. The Bell player morph uses a separate downsampled backdrop
path and should not be treated as fixed by input handling.
