/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.popup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Window
import kotlin.math.roundToInt

private class InWindowPopupHost(val window: WindowInfo, val awtWindow: Window?) {
    val entries = mutableStateListOf<InWindowPopupEntry>()
}

private data class InWindowPopupContent(
    val context: CompositionLocalContext,
    val position: PopupPositionProvider,
    val dismiss: (() -> Unit)?,
    val properties: PopupProperties,
    val content: @Composable () -> Unit,
)

private class InWindowPopupEntry {
    var anchor by mutableStateOf<IntRect?>(null)
    var request by mutableStateOf<InWindowPopupContent?>(null)
}

private val LocalInWindowPopupHost = staticCompositionLocalOf<InWindowPopupHost?> { null }

@Composable
private fun currentInWindowPopupHost(): InWindowPopupHost? {
    val host = LocalInWindowPopupHost.current ?: return null
    val awt = LocalAwtWindow.current
    // Text editing may wrap WindowInfo to hide native chrome without changing scenes.
    return host.takeIf {
        if (it.awtWindow != null || awt != null) it.awtWindow === awt
        else it.window === LocalWindowInfo.current
    }
}

@Composable
internal fun usesInWindowPopup(): Boolean = currentInWindowPopupHost() != null

/**
 * Mount anchored Glasmio presentations above the content in the existing Compose scene.
 * Place this outside application backdrop capture, so a menu never captures its own output.
 * Does not change the global Compose popup/dialog layer mode.
 */
@Composable
fun GlasmioInWindowPopupHost(content: @Composable () -> Unit) {
    val window = LocalWindowInfo.current
    val awt = LocalAwtWindow.current
    val host = remember(window, awt) { InWindowPopupHost(window, awt) }
    val priorFocus = remember { FocusRequester() }
    var hadPopupFocus by remember(host) { mutableStateOf(false) }
    val focused = window.isWindowFocused
    val active = host.entries.lastOrNull { it.anchor != null && it.request?.properties?.focusable == true }
    LaunchedEffect(host, active, focused) {
        if (active == null && hadPopupFocus && focused) {
            hadPopupFocus = false
            priorFocus.requestFocus(FocusDirection.Enter)
        } else if (active != null && focused) {
            hadPopupFocus = true
        }
    }
    // Presentation capture is a sibling of this layer, never its ancestor.
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalInWindowPopupHost provides host) {
            Box(Modifier.fillMaxSize().focusRequester(priorFocus).focusRestorer().focusGroup()) {
                content()
            }
            if (host.entries.isNotEmpty()) {
                var origin by remember(host) { mutableStateOf(IntOffset.Zero) }
                Box(
                    Modifier.matchParentSize().clipToBounds().onGloballyPositioned {
                        val bounds = it.boundsInWindow(clipBounds = false)
                        if (bounds.left.isFinite() && bounds.top.isFinite()) {
                            origin = IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt())
                        }
                    }
                ) {
                    for (entry in host.entries) key(entry) {
                        InWindowPopupSurface(entry, active === entry, focused, origin)
                    }
                }
            }
        }
    }
}

/** True means the request belongs to the current scene: never fall through to a native popup. */
@Composable
internal fun mountInWindowPopup(
    position: PopupPositionProvider,
    onDismissRequest: (() -> Unit)?,
    properties: PopupProperties,
    content: @Composable () -> Unit,
): Boolean {
    val host = currentInWindowPopupHost() ?: return false
    val entry = remember(host) { InWindowPopupEntry() }
    val context = currentCompositionLocalContext
    Layout(
        content = {},
        modifier = Modifier.onGloballyPositioned { coordinates ->
            val parent = coordinates.parentLayoutCoordinates ?: coordinates
            val bounds = parent.boundsInWindow(clipBounds = false)
            if (bounds.left.isFinite() && bounds.top.isFinite() &&
                bounds.right.isFinite() && bounds.bottom.isFinite()
            ) {
                entry.anchor = IntRect(
                    bounds.left.roundToInt(), bounds.top.roundToInt(),
                    bounds.right.roundToInt(), bounds.bottom.roundToInt(),
                )
            }
        },
    ) { _, _ -> layout(0, 0) {} }
    SideEffect { entry.request = InWindowPopupContent(context, position, onDismissRequest, properties, content) }
    DisposableEffect(host, entry) {
        host.entries.add(entry)
        onDispose { host.entries.remove(entry) }
    }
    return true
}

@Composable
private fun InWindowPopupSurface(
    entry: InWindowPopupEntry,
    active: Boolean,
    windowFocused: Boolean,
    rootOrigin: IntOffset,
) {
    val request = entry.request ?: return
    val anchor = entry.anchor ?: return
    val dismiss by rememberUpdatedState(request.dismiss)
    val focus = remember { FocusRequester() }
    var wasFocused by remember { mutableStateOf(false) }
    if (active) {
        LaunchedEffect(windowFocused) {
            if (windowFocused) {
                wasFocused = true
                focus.requestFocus()
            } else if (wasFocused && request.properties.dismissOnClickOutside) {
                dismiss?.invoke()
            }
        }
    }

    // Positioned content draws above this pointer surface and gets first choice
    // of hits. An outside press cannot click or scroll the underlying page.
    val dismissOutside = active && request.properties.dismissOnClickOutside && request.dismiss != null
    if (dismissOutside) {
        Box(Modifier.fillMaxSize().pointerInput(entry) {
            awaitEachGesture {
                val press = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                press.consume()
                dismiss?.invoke()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        })
    }

    val input = if (active) {
        Modifier.onPreviewKeyEvent { event ->
            if (event.key != Key.Escape || !request.properties.dismissOnBackPress || dismiss == null) {
                false
            } else {
                if (event.type == KeyEventType.KeyUp) dismiss?.invoke()
                true
            }
        }.focusProperties {
            onExit = {
                when (requestedFocusDirection) {
                    FocusDirection.Next, FocusDirection.Previous, FocusDirection.Left,
                    FocusDirection.Right, FocusDirection.Up, FocusDirection.Down -> cancelFocusChange()
                    else -> Unit
                }
            }
        }.focusRequester(focus).focusable()
    } else Modifier

    CompositionLocalProvider(request.context) {
        Layout(
            content = {
                Box(input.semantics { popup() }) {
                    request.content()
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, available ->
            val content = measurables.single().measure(
                Constraints(maxWidth = available.maxWidth, maxHeight = available.maxHeight)
            )
            val window = IntSize(available.maxWidth, available.maxHeight)
            val size = IntSize(content.width, content.height)
            val position = request.position.calculatePosition(anchor, window, layoutDirection, size) - rootOrigin
            val fitted = if (request.properties.clippingEnabled) IntOffset(
                position.x.coerceIn(0, (window.width - size.width).coerceAtLeast(0)),
                position.y.coerceIn(0, (window.height - size.height).coerceAtLeast(0)),
            ) else position
            layout(window.width, window.height) { content.place(fitted.x, fitted.y) }
        }
    }
}
