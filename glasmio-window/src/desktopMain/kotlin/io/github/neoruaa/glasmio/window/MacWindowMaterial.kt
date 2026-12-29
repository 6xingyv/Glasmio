/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.github.neoruaa.glasmio.window

import androidx.compose.ui.awt.ComposeWindow
import java.awt.EventQueue
import java.awt.Window
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

internal fun macWindowMaterialSupport(material: WindowMaterial): WindowMaterialStatus? = when (material) {
    WindowMaterial.None -> WindowMaterialStatus.Disabled
    WindowMaterial.Vibrancy -> null
    WindowMaterial.Mica, WindowMaterial.Acrylic, WindowMaterial.HostAcrylic -> WindowMaterialStatus.Unsupported
}

internal fun installMacWindowMaterial(
    window: Window,
    material: WindowMaterial,
    dark: Boolean,
): WindowMaterialInstallation {
    macWindowMaterialSupport(material)?.let { return WindowMaterialInstallation(it) }
    if (window !is ComposeWindow || !window.isTransparent) {
        return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    }
    // Compose/Skiko's public handle is borrowed from the displayable AWT peer.
    // Never access it from AppKit's main thread, or after the peer has been removed.
    if (!EventQueue.isDispatchThread() || !window.isDisplayable) {
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    val handle = window.windowHandle
    if (handle == 0L) return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    MacWindowMaterialBridge.failure?.let { return WindowMaterialInstallation(it) }
    val token = try {
        MacWindowMaterialBridge.install(handle, dark)
    } catch (_: LinkageError) {
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    if (token <= 0L) {
        return WindowMaterialInstallation(
            if (token == -1L) WindowMaterialStatus.Unsupported else WindowMaterialStatus.Failed,
        )
    }
    val release = AtomicLong(token)
    return WindowMaterialInstallation(WindowMaterialStatus.AppliedCompositorOnly) {
        val current = release.getAndSet(0)
        if (current != 0L) MacWindowMaterialBridge.remove(current)
    }
}

internal object MacWindowMaterialBridge {
    val failure: WindowMaterialStatus? by lazy { loadMacWindowMaterialBridge() }

    external fun install(window: Long, dark: Boolean): Long

    external fun remove(token: Long)

    external fun captionObserverVersion(): Int

    external fun observeCaption(window: Long, receiver: MacCaptionReceiver): Long

    external fun removeCaptionObserver(token: Long)

    external fun showSharePicker(window: Long, text: String, isLink: Boolean): Boolean
}

private fun loadMacWindowMaterialBridge(): WindowMaterialStatus? = try {
    // Signed or hardened hosts can package and sign the dylib themselves.
    val override = System.getProperty("glasmio.window.macos.library")
    if (override != null) {
        val path = Path.of(override)
        require(path.isAbsolute) { "glasmio.window.macos.library must be an absolute path" }
        System.load(path.toString())
        null
    } else {
        val arch = when (System.getProperty("os.arch")) {
            "aarch64", "arm64" -> "arm64"
            "x86_64", "amd64" -> "x64"
            else -> null
        }
        if (arch == null) WindowMaterialStatus.Unsupported else loadBundledMacWindowBridge(arch)
    }
} catch (_: IOException) {
    WindowMaterialStatus.Failed
} catch (_: IllegalArgumentException) {
    WindowMaterialStatus.Failed
} catch (_: SecurityException) {
    WindowMaterialStatus.Failed
} catch (_: LinkageError) {
    WindowMaterialStatus.Failed
}

private fun loadBundledMacWindowBridge(arch: String): WindowMaterialStatus? {
    val name = "libglasmio_window_macos.dylib"
    val stream = MacWindowMaterialBridge::class.java.getResourceAsStream("/glasmio-window/macos/$arch/$name")
        ?: return WindowMaterialStatus.Unsupported
    stream.use { input ->
        val path = Files.createTempFile("glasmio-window-macos-", ".dylib")
        try {
            Files.newOutputStream(path).use { input.copyTo(it) }
            System.load(path.toAbsolutePath().toString())
        } finally {
            // macOS permits unlinking the loaded image. Cleanup failure is not a load failure.
            try {
                Files.deleteIfExists(path)
            } catch (_: IOException) {
                path.toFile().deleteOnExit()
            }
        }
    }
    return null
}
