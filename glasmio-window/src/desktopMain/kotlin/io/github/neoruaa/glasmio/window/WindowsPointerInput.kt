// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import org.jetbrains.skiko.SkiaLayer
import java.awt.Canvas
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.nio.file.Files
import java.nio.file.Path
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

enum class WindowsPointerSource {
    Unknown, Mouse, Touch, Touchpad, Pen,
}

private fun sourceFromAbi(value: Int): WindowsPointerSource =
    WindowsPointerSource.entries.getOrElse(value) { WindowsPointerSource.Unknown }

private val modalityByWindow = WeakHashMap<Window, androidx.compose.runtime.MutableState<WindowsPointerSource>>()
private val unknown = mutableStateOf(WindowsPointerSource.Unknown)
private fun windowSource(window: Window): androidx.compose.runtime.MutableState<WindowsPointerSource> =
    synchronized(modalityByWindow) {
        modalityByWindow.getOrPut(window) { mutableStateOf(WindowsPointerSource.Unknown) }
    }

/** A physical source from this window's native input dispatch, not a guess from delta or AWT type. */
@Composable
fun rememberWindowsPointerSource(window: Window?): State<WindowsPointerSource> =
    remember(window) { window?.let(::windowSource) ?: unknown }

internal interface WindowsPointerNotify : StdCallLibrary.StdCallCallback {
    fun invoke(owner: Pointer, canvas: Pointer, token: Long, source: Int)
}

internal interface WindowsPointerBridge : StdCallLibrary {
    fun glasmio_appwindow_pointer_bind(
        owner: Pointer, token: Long, canvas: Pointer?, callback: WindowsPointerNotify?,
    ): Int
}

internal val pointerBridge: WindowsPointerBridge? by lazy {
    try {
        val selected = System.getProperty("glasmio.windows.appWindowCaptionDll")
            ?: System.getenv("GLASMIO_WINDOWS_APPWINDOW_CAPTION_DLL")
        val path = if (selected != null) Path.of(selected).takeIf { it.isAbsolute && Files.isRegularFile(it) }
            else packagedWindowsAppWindowCaption()
        path?.let { Native.load(it.toString(), WindowsPointerBridge::class.java) }
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }
}

private val activePointerSubscriptions = ConcurrentHashMap<Long, WindowPointerSubscription>()

// JNA callback must remain strongly rooted until the last queued native detach.
// Rooting it for the library's lifetime avoids use-after-free while a HWND is closing.
private val notifyPointer = object : WindowsPointerNotify {
    override fun invoke(owner: Pointer, canvas: Pointer, token: Long, source: Int) {
        val subscription = activePointerSubscriptions[token] ?: return
        if (subscription.hwnd != owner) return
        subscription.publish(canvas, sourceFromAbi(source))
    }
}

private fun findPrimaryInputCanvas(window: Window): Canvas? {
    val candidates = mutableListOf<Canvas>()
    fun visit(component: Component) {
        if (component is SkiaLayer) {
            val canvas = component.canvas
            if (canvas.isDisplayable && SwingUtilities.getWindowAncestor(canvas) === window) {
                candidates += canvas
            }
            return
        }
        if (component is Container) component.components.forEach(::visit)
    }
    visit(window)
    return candidates.singleOrNull()
}

internal class WindowPointerSubscription(
    private val window: Window,
    val hwnd: Pointer,
    private val token: Long,
    private val bridge: WindowsPointerBridge,
) {
    val source = windowSource(window)
    // This is the requested HWND, not an acknowledgement from the owner thread.
    private var requestedCanvas: Pointer? = null
    private var live = false
    private var unavailable = false
    private var closed = false
    private var watchedCanvas: Canvas? = null
    private val canvasLifecycle = HierarchyListener { event ->
        if (event.changeFlags and (HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() or
                HierarchyEvent.PARENT_CHANGED.toLong()) != 0L
        ) {
            // Reconcile after AWT finishes detaching/recreating the peer.
            EventQueue.invokeLater(::refresh)
        }
    }

    private data class NativeObservation(val canvas: Pointer, val source: WindowsPointerSource)
    private val pendingObservation = AtomicReference<NativeObservation?>(null)

    // Owner dispatch is ordered, but it runs ahead of the AWT event queue. Do not
    // replay stale intermediate modes on EDT after a newer native event was seen.
    fun publish(canvas: Pointer, observed: WindowsPointerSource) {
        if (pendingObservation.getAndSet(NativeObservation(canvas, observed)) != null) return
        EventQueue.invokeLater {
            val latest = pendingObservation.getAndSet(null) ?: return@invokeLater
            if (activePointerSubscriptions[token] === this && requestedCanvas == latest.canvas)
                source.value = latest.source
        }
    }

    /** Called from the caption owner's bounded EDT attach/layout refresh. */
    fun refresh() {
        if (closed || unavailable) return
        val canvas = findPrimaryInputCanvas(window)
        val peerChanged = canvas !== watchedCanvas
        if (peerChanged) {
            watchedCanvas?.removeHierarchyListener(canvasLifecycle)
            watchedCanvas = canvas
            canvas?.addHierarchyListener(canvasLifecycle)
        }
        val pointer = canvas?.let { runCatching { Native.getComponentPointer(it) }.getOrNull() }
        if (!peerChanged && pointer == requestedCanvas) return
        // The previous canvas's last source cannot classify this peer. In
        // particular, a new native State starts Unknown and need not receive a
        // positively identified mouse event to clear the previous device.
        pendingObservation.set(null)
        source.value = WindowsPointerSource.Unknown
        requestedCanvas = pointer
        if (pointer != null && !live) {
            activePointerSubscriptions[token] = this
            live = true
        }
        try {
            if (bridge.glasmio_appwindow_pointer_bind(
                    hwnd, token, pointer, if (pointer != null) notifyPointer else null,
                ) < 0
            ) {
                // Do not admit late observations from the previous peer when
                // the new request is rejected. A later refresh may retry.
                requestedCanvas = null
                return
            }
        } catch (_: UnsatisfiedLinkError) {
            unavailable = true
            close()
        } catch (_: RuntimeException) {
            unavailable = true
            close()
        }
    }

    /** Caption close destroys the native binding on its original dispatch thread. */
    fun close() {
        closed = true
        activePointerSubscriptions.remove(token, this)
        watchedCanvas?.removeHierarchyListener(canvasLifecycle)
        watchedCanvas = null
        pendingObservation.set(null)
        requestedCanvas = null
        source.value = WindowsPointerSource.Unknown
        live = false
    }
}
