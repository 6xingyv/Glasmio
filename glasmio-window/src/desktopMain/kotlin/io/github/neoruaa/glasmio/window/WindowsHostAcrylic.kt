// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.beans.PropertyChangeListener
import java.util.logging.Logger

internal const val DWM_USE_HOST_BACKDROP = 17
private const val DWM_NO_STOCK_MATERIAL = 1
private val log = Logger.getLogger("io.github.neoruaa.glasmio.window.hostacrylic")

internal fun Component.skiaLayers(): Sequence<SkiaLayer> = sequence {
    if (this@skiaLayers is SkiaLayer) yield(this@skiaLayers)
    else if (this@skiaLayers is Container) {
        for (child in this@skiaLayers.components) yieldAll(child.skiaLayers())
    }
}

internal fun installWindowsHostAcrylic(
    window: Window,
    owner: Pointer,
    dark: Boolean,
    ownerAlive: () -> Boolean,
    attributes: DwmAttributes,
): WindowMaterialInstallation {
    check(EventQueue.isDispatchThread())
    val skia = window.skiaLayers().filter {
        it.isDisplayable && it.transparency && it.renderApi == GraphicsApi.DIRECT3D
    }.singleOrNull() ?: return WindowMaterialInstallation(
        if (window.isShowing) WindowMaterialStatus.Unsupported else WindowMaterialStatus.Failed,
    )
    // Skiko exposes the actual HWND publicly. Never enumerate arbitrary HWNDs
    // or replace the renderer's top composition target.
    val content = skia.contentHandle
    if (content == 0L || content == Pointer.nativeValue(owner)) {
        return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    }
    val bridge = WindowsHostAcrylicBridge.api
        ?: return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    val lease = HostBackdropLease.acquire(attributes)
        ?: return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    val output = PointerByReference()
    var transferred = false
    try {
        val hr = bridge.glasmio_host_acrylic_open(owner, Pointer(content), if (dark) 1 else 0, output)
        val handle = output.value
        if (hr < 0 || handle == null) {
            log.fine { "HostAcrylic native attachment rejected: 0x${hr.toUInt().toString(16)}" }
            return WindowMaterialInstallation(WindowMaterialStatus.Failed)
        }
        var closed = false
        var updateQueued = false
        fun scheduleUpdate() {
            if (!closed && !updateQueued) {
                updateQueued = true
                EventQueue.invokeLater {
                    updateQueued = false
                    if (!closed && ownerAlive() && skia.isDisplayable) {
                        val result = bridge.glasmio_host_acrylic_update(handle, if (dark) 1 else 0)
                        if (result < 0) log.fine { "HostAcrylic DPI update rejected: 0x${result.toUInt().toString(16)}" }
                    }
                }
            }
        }
        val dpiListener = PropertyChangeListener { scheduleUpdate() }
        val sizeListener = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = scheduleUpdate()
        }
        skia.addPropertyChangeListener("graphicsConfiguration", dpiListener)
        skia.addComponentListener(sizeListener)
        transferred = true
        return WindowMaterialInstallation(WindowMaterialStatus.AppliedCompositorOnly) {
            if (!closed) {
                closed = true
                skia.removePropertyChangeListener("graphicsConfiguration", dpiListener)
                skia.removeComponentListener(sizeListener)
                try {
                    bridge.glasmio_host_acrylic_close(handle)
                } finally {
                    if (ownerAlive()) lease.restore()
                }
            }
        }
    } finally {
        if (!transferred) {
            try {
                output.value?.let(bridge::glasmio_host_acrylic_close)
            } finally {
                if (ownerAlive()) lease.restore()
            }
        }
    }
}

/** A small per-HWND transaction; a HostAcrylic tree must not sit on a stock DWM backdrop. */
internal class HostBackdropLease private constructor(
    private val attributes: DwmAttributes,
    private val previousHost: Int?,
    private val previousMaterial: Int,
) {
    private var restored = false
    fun restore() {
        if (restored) return
        restored = true
        // Microsoft guarantees Set for this flag, not Get. On the fresh
        // Glasmio-owned HWND this installation is its only owner; restore
        // the default disabled state when read-back is unavailable.
        val currentHost = attributes.read(DWM_USE_HOST_BACKDROP)
        if (previousHost != 1 && (currentHost == null || currentHost == 1)) {
            attributes.write(DWM_USE_HOST_BACKDROP, previousHost ?: 0)
        }
        if (previousMaterial != DWM_NO_STOCK_MATERIAL &&
            attributes.read(DWM_BACKDROP_TYPE) == DWM_NO_STOCK_MATERIAL
        ) {
            attributes.write(DWM_BACKDROP_TYPE, previousMaterial)
        }
    }

    companion object {
        fun acquire(attributes: DwmAttributes): HostBackdropLease? {
            val previousMaterial = attributes.read(DWM_BACKDROP_TYPE) ?: return null
            val previousHost = attributes.read(DWM_USE_HOST_BACKDROP)
            if (previousMaterial != DWM_NO_STOCK_MATERIAL &&
                !attributes.write(DWM_BACKDROP_TYPE, DWM_NO_STOCK_MATERIAL)
            ) return null
            val lease = HostBackdropLease(attributes, previousHost, previousMaterial)
            var ready = false
            try {
                if (previousHost != 1 && !attributes.write(DWM_USE_HOST_BACKDROP, 1)) return null
                if (attributes.read(DWM_BACKDROP_TYPE) != DWM_NO_STOCK_MATERIAL ||
                    attributes.read(DWM_USE_HOST_BACKDROP)?.let { it != 1 } == true
                ) return null
                ready = true
                return lease
            } finally {
                if (!ready) lease.restore()
            }
        }
    }
}

internal fun windowsHostAcrylicBridgeAvailable(): Boolean =
    WindowsHostAcrylicBridge.api != null

internal interface WindowsHostAcrylicBridge : StdCallLibrary {
    fun glasmio_host_acrylic_abi(): Int
    fun glasmio_host_acrylic_open(owner: Pointer, content: Pointer, dark: Int, output: PointerByReference): Int
    fun glasmio_host_acrylic_update(handle: Pointer, dark: Int): Int
    fun glasmio_host_acrylic_close(handle: Pointer)
    fun glasmio_native_caption_abi(): Int
    fun glasmio_native_caption_open(owner: Pointer, content: Pointer, resizable: Int, dark: Int, output: PointerByReference): Int
    fun glasmio_native_caption_snapshot(handle: Pointer, values: IntArray, count: Int): Int
    fun glasmio_native_caption_update(handle: Pointer, dark: Int)
    fun glasmio_native_caption_close(handle: Pointer)

    companion object {
        val api: WindowsHostAcrylicBridge? by lazy {
            val arch = when (System.getProperty("os.arch")) {
                "amd64", "x86_64" -> "x64"
                else -> return@lazy null
            }
            val resource = "/glasmio-window/windows/$arch/glasmio-host-acrylic.dll"
            val loader = WindowsHostAcrylicBridge::class.java.classLoader
            if (WindowsHostAcrylicBridge::class.java.getResource(resource) == null) return@lazy null
            try {
                val dll = Native.extractFromResourcePath(resource, loader)
                Native.load(dll.absolutePath, WindowsHostAcrylicBridge::class.java)
                    .takeIf { it.glasmio_host_acrylic_abi() == 1 }
            } catch (error: Exception) {
                log.fine { "HostAcrylic bridge unavailable: ${error.javaClass.simpleName}" }
                null
            } catch (_: LinkageError) {
                null
            }
        }
    }
}
