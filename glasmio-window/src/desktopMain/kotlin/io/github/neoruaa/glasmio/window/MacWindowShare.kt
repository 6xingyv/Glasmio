/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.github.neoruaa.glasmio.window

import androidx.compose.ui.awt.ComposeWindow
import java.awt.EventQueue
import java.awt.Window

/**
 * Requests the macOS sharing picker for the actual [window]. Call on the AWT event dispatch thread.
 * Set [isLink] for an HTTP(S) URL; otherwise [text] is shared unchanged as plain text.
 * A true result means the picker was scheduled, never that the item was sent.
 * False leaves the item and clipboard untouched.
 */
fun showMacWindowSharePicker(window: Window, text: String, isLink: Boolean = false): Boolean {
    if (!System.getProperty("os.name", "").startsWith("Mac") || !EventQueue.isDispatchThread() ||
        window !is ComposeWindow || !window.isDisplayable || !window.isShowing || text.isBlank()
    ) {
        return false
    }
    val handle = runCatching { window.windowHandle }.getOrDefault(0L)
    if (handle == 0L || MacWindowMaterialBridge.failure != null) return false
    return try {
        MacWindowMaterialBridge.showSharePicker(handle, text, isLink)
    } catch (_: LinkageError) {
        // An older, separately signed bridge may not yet export the picker.
        false
    }
}
