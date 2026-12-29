// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.window.FrameWindowScope
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.awt.Color
import java.awt.EventQueue
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
import java.util.logging.Logger
import javax.swing.Timer
import org.jetbrains.skiko.GraphicsApi

/**
 * Physical pixels in the main Compose canvas, not logical left/right.
 * The side insets are for the title row only; normal page content starts at
 * [topPx] and uses the full canvas width. Caption buttons are owned by DWM.
 */
data class WindowsCaptionSafeArea(
    val buttonsPx: IntRect,
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val dpi: Int,
    val maximized: Boolean,
)

/** The calling window host may provide the measured native geometry to its content. */
val LocalWindowsCaptionSafeArea = staticCompositionLocalOf<WindowsCaptionSafeArea?> { null }

enum class WindowsNativeCaptionStatus { Pending, Ready, Fallback }

data class WindowsNativeCaptionState(
    val status: WindowsNativeCaptionStatus,
    val safeArea: WindowsCaptionSafeArea? = null,
)

private val captionLog = Logger.getLogger("io.github.neoruaa.glasmio.window.caption")

internal fun captionSafeArea(values: IntArray): WindowsCaptionSafeArea? {
    if (values.size != 8) return null
    val (dpi, left, top, right, bottom) = values
    val width = values[5]
    val height = values[6]
    // DWM's RECT is undefined on hidden/iconic windows. Do not turn an
    // empty, stale or incompatible rectangle into fabricated caption insets.
    if (dpi !in 48..768 || width <= 0 || height <= 0 ||
        left >= right || top >= bottom || left >= width || right <= 0 || top >= height || bottom <= 0
    ) return null
    val rect = IntRect(left.coerceAtLeast(0), top.coerceAtLeast(0), right.coerceAtMost(width), bottom.coerceAtMost(height))
    val onLeft = rect.left <= width - rect.right
    return WindowsCaptionSafeArea(
        buttonsPx = rect,
        leftPx = if (onLeft) rect.right else 0,
        topPx = rect.bottom,
        rightPx = if (onLeft) 0 else width - rect.left,
        dpi = dpi,
        maximized = values[7] != 0,
    )
}

/**
 * Keep the Windows compositor's native caption/resize frame on the same
 * transparent main Window used by HostAcrylic. Construct the caller window
 * with transparent=true and undecorated=true; the separate Direct3D canvas
 * keeps its alpha while the top-level HWND becomes rectangular. Do not
 * install in a Dialog or use interactive content within the title strip.
 *
 * Draw client caption controls only in [WindowsNativeCaptionStatus.Fallback].
 * The returned bounds, when available, are physical pixels. DWM places its
 * own controls; an application cannot freely reposition them.
 */
@Composable
fun FrameWindowScope.rememberWindowsNativeCaption(
    dark: Boolean,
    enabled: Boolean = true,
): WindowsNativeCaptionState {
    val owner = window
    val darkMode by rememberUpdatedState(dark)
    var state by remember(owner, enabled) {
        mutableStateOf(
            WindowsNativeCaptionState(if (enabled) WindowsNativeCaptionStatus.Pending else WindowsNativeCaptionStatus.Fallback),
        )
    }
    var applyTheme by remember(owner, enabled) { mutableStateOf<(Boolean) -> Unit>({}) }

    DisposableEffect(owner, enabled) {
        val bridge = if (enabled && System.getProperty("os.name").startsWith("Windows")) {
            WindowsHostAcrylicBridge.api?.takeIf {
                try { it.glasmio_native_caption_abi() == 1 } catch (_: LinkageError) { false }
            }
        } else null
        if (bridge == null) {
            state = WindowsNativeCaptionState(WindowsNativeCaptionStatus.Fallback)
            onDispose { }
        } else {
            var handle: Pointer? = null
            var originalBackground: Color? = null
            var hasBackgroundLease = false
            var closed = false
            var restored = false
            var lastOwner: Pointer? = null
            var scheduled = false
            var retries = 0
            val geometry = IntArray(8)
            var refresh: () -> Unit = {}
            val acquireRetry = Timer(60) { refresh() }.apply { isRepeats = false }

            fun clear() {
                acquireRetry.stop()
                applyTheme = {}
                try {
                    handle?.let(bridge::glasmio_native_caption_close)
                } finally {
                    handle = null
                    if (hasBackgroundLease) owner.background = originalBackground
                    hasBackgroundLease = false
                }
            }

            fun fail(message: String) {
                captionLog.info("Native frame fallback: " + message)
                clear()
                state = WindowsNativeCaptionState(WindowsNativeCaptionStatus.Fallback)
                restored = true
            }

            // Called from the EDT. Never query DWM synchronously inside a
            // native sizing callback or do periodic readback during steady-state.
            refresh = refresh@{
                acquireRetry.stop()
                if (closed || restored || !owner.isDisplayable || !owner.isShowing ||
                    (owner.extendedState and java.awt.Frame.ICONIFIED) != 0
                ) return@refresh
                try {
                    val pointer = Native.getWindowPointer(owner)
                    if (lastOwner != pointer) {
                        clear()
                        lastOwner = pointer
                        retries = 0
                    }
                    val current = handle ?: run {
                        val layer = owner.skiaLayers().filter {
                            it.isDisplayable && it.transparency && it.renderApi == GraphicsApi.DIRECT3D
                        }.singleOrNull()
                        val child = layer?.contentHandle
                        if (child == null || child == 0L || !owner.isUndecorated || !owner.isTransparent) {
                            if (++retries < 10) acquireRetry.restart()
                            else fail("No suitable transparent Direct3D canvas for the native frame")
                            return@refresh
                        }
                        // Remove AWT per-pixel layering through its public API.
                        // ComposeWindowPanel's alpha mode was already set and is
                        // independent of this outer Window AWT background.
                        originalBackground = owner.background
                        hasBackgroundLease = true
                        owner.background = Color.BLACK
                        val output = PointerByReference()
                        val hr = bridge.glasmio_native_caption_open(
                            pointer, Pointer(child), if (owner.isResizable) 1 else 0, if (darkMode) 1 else 0, output,
                        )
                        val next = output.value
                        if (hr < 0 || next == null) {
                            fail("Native frame open rejected: 0x" + hr.toUInt().toString(16))
                            return@refresh
                        }
                        handle = next
                        retries = 0
                        applyTheme = {
                            bridge.glasmio_native_caption_update(next, if (it) 1 else 0)
                            EventQueue.invokeLater { refresh() }
                        }
                        next
                    }
                    val hr = bridge.glasmio_native_caption_snapshot(current, geometry, geometry.size)
                    val measured = if (hr == 0) captionSafeArea(geometry) else null
                    if (measured != null) {
                        if (state.safeArea == null) captionLog.info("Native caption measured: " + measured)
                        retries = 0
                        state = WindowsNativeCaptionState(WindowsNativeCaptionStatus.Ready, measured)
                    } else if (hr < 0) {
                        if (state.safeArea == null || ++retries >= 3) {
                            fail("Native frame measurement rejected: 0x" + hr.toUInt().toString(16))
                        } else acquireRetry.restart()
                    } else if (++retries < 10) {
                        acquireRetry.restart()
                    } else if (state.safeArea == null) {
                        fail("DWM did not expose working native caption hit targets")
                    }
                    // If already attached, retain last valid physical bounds
                    // across a transient invalid resize/visibility measurement.
                } catch (e: RuntimeException) {
                    fail("Native frame unavailable: " + e.javaClass.simpleName)
                } catch (e: LinkageError) {
                    fail("Native frame unavailable: " + e.javaClass.simpleName)
                }
            }

            fun schedule() {
                if (closed || restored || scheduled) return
                scheduled = true
                EventQueue.invokeLater {
                    scheduled = false
                    retries = 0
                    refresh()
                }
            }

            val component = object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) = schedule()
                override fun componentMoved(e: ComponentEvent) = schedule()
                override fun componentShown(e: ComponentEvent) = schedule()
            }
            val nativeWindow = object : WindowAdapter() {
                override fun windowActivated(e: WindowEvent) = schedule()
                override fun windowDeactivated(e: WindowEvent) = schedule()
                override fun windowStateChanged(e: WindowEvent) = schedule()
            }
            val hierarchy = HierarchyListener { event ->
                if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) {
                    if (!owner.isDisplayable) {
                        clear()
                        lastOwner = null
                        restored = false
                        state = WindowsNativeCaptionState(WindowsNativeCaptionStatus.Pending)
                    }
                    schedule()
                }
            }
            val property = PropertyChangeListener { schedule() }
            owner.addComponentListener(component)
            owner.addHierarchyListener(hierarchy)
            owner.addWindowListener(nativeWindow)
            owner.addWindowStateListener(nativeWindow)
            owner.addPropertyChangeListener("graphicsConfiguration", property)
            owner.addPropertyChangeListener("componentOrientation", property)
            schedule()
            onDispose {
                closed = true
                owner.removeComponentListener(component)
                owner.removeHierarchyListener(hierarchy)
                owner.removeWindowListener(nativeWindow)
                owner.removeWindowStateListener(nativeWindow)
                owner.removePropertyChangeListener("graphicsConfiguration", property)
                owner.removePropertyChangeListener("componentOrientation", property)
                clear()
                refresh = {}
            }
        }
    }
    DisposableEffect(dark, applyTheme) {
        applyTheme(dark)
        onDispose {}
    }
    return state
}
