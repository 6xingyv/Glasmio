/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.FrameWindowScope
import java.awt.EventQueue
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

/** Native caption buttons in physical top-left client directions, expressed in Compose dp. */
data class MacTrafficLightBounds(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp)

/**
 * Observe the visible native close/minimize/zoom hit targets, not a simulated caption.
 *
 * [extendContent] opts a decorated main window into OpenJDK's full-content client mode.
 * The real caption traffic lights remain in place; apply the returned rectangle only to
 * the specific content hit targets that intersect it. Never pad the sidebar's surface.
 * A conventional title bar, hidden/fullscreen caption or unavailable native bridge
 * reports null. No window properties are changed when the required bridge is missing.
 */
@Composable
fun FrameWindowScope.rememberMacTrafficLightBounds(extendContent: Boolean = false): MacTrafficLightBounds? {
    val owner = window
    var bounds by remember(owner, extendContent) { mutableStateOf<MacCaptionPixels?>(null) }
    DisposableEffect(owner, extendContent) {
        val observer = if (canObserveMacCaption(owner)) {
            MacCaptionLifecycle(owner, extendContent) { bounds = it }.also { it.start() }
        } else null
        onDispose { observer?.close() }
    }
    return bounds?.toBounds(LocalDensity.current)
}

private fun canObserveMacCaption(owner: ComposeWindow): Boolean =
    System.getProperty("os.name").startsWith("Mac") && !owner.isUndecorated && runCatching {
        MacWindowMaterialBridge.failure == null && MacWindowMaterialBridge.captionObserverVersion() == 1
    }.getOrDefault(false)

internal data class MacCaptionPixels(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun toBounds(density: Density): MacTrafficLightBounds? {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() ||
            left < 0 || top < 0 || right <= left || bottom <= top
        ) return null
        return with(density) {
            MacTrafficLightBounds(left.toFloat().toDp(), top.toFloat().toDp(), right.toFloat().toDp(),
                bottom.toFloat().toDp())
        }
    }
}

/** Called by AppKit; never wait on EDT or mutate Compose state directly from the native thread. */
internal class MacCaptionReceiver(private val update: (MacCaptionPixels?) -> Unit) {
    // Only read/write on EDT; queued stale native callbacks are dropped after peer replacement.
    var disposed = false

    @Suppress("unused") // JNI callback, keep the signature stable.
    fun onBounds(left: Double, top: Double, right: Double, bottom: Double) {
        EventQueue.invokeLater {
            if (!disposed) {
                update(if (right > left && bottom > top) MacCaptionPixels(left, top, right, bottom) else null)
            }
        }
    }
}

private class MacCaptionLifecycle(
    private val owner: ComposeWindow,
    private val extendContent: Boolean,
    private val onBounds: (MacCaptionPixels?) -> Unit,
) {
    private var token = 0L
    private var closed = false
    private var receiver: MacCaptionReceiver? = null
    private val keys = listOf("apple.awt.fullWindowContent", "apple.awt.transparentTitleBar", "apple.awt.windowTitleVisible")
    private val value = listOf(true, true, false)
    private var original: List<Any?>? = null
    private val hierarchy = HierarchyListener { event ->
        if (event.changeFlags and (HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() or
                HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L
        ) {
            if (!owner.isDisplayable) stopObservation()
            else EventQueue.invokeLater(::update)
        }
    }

    fun start() {
        if (extendContent) {
            // JDK's Mac peer picks these up both at peer construction and through
            // the root-pane client property listeners. Do not toggle Window transparency.
            original = keys.map(owner.rootPane::getClientProperty)
            keys.forEachIndexed { i, key -> owner.rootPane.putClientProperty(key, value[i]) }
        }
        owner.addHierarchyListener(hierarchy)
        EventQueue.invokeLater(::update)
    }

    private fun update() {
        if (closed || !owner.isDisplayable || !owner.isShowing || token != 0L) return
        val handle = runCatching { owner.windowHandle }.getOrDefault(0L)
        if (handle != 0L) {
            val next = MacCaptionReceiver(onBounds)
            token = MacWindowMaterialBridge.observeCaption(handle, next)
            if (token != 0L) receiver = next
        }
        // Do not leave content under the native caption without valid geometry support.
        if (token == 0L && extendContent) restoreProperties()
    }

    private fun stopObservation() {
        receiver?.disposed = true
        receiver = null
        if (token != 0L) MacWindowMaterialBridge.removeCaptionObserver(token)
        token = 0L
        if (!closed) onBounds(null)
    }

    private fun restoreProperties() {
        val saved = original ?: return
        original = null
        keys.forEachIndexed { i, key ->
            if (owner.rootPane.getClientProperty(key) == value[i]) owner.rootPane.putClientProperty(key, saved[i])
        }
    }

    fun close() {
        closed = true
        owner.removeHierarchyListener(hierarchy)
        stopObservation()
        restoreProperties()
    }
}
