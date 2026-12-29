// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.window.FrameWindowScope
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowStateListener
import java.beans.PropertyChangeListener
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Logger
import javax.swing.Timer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor

data class WindowsAppWindowCaptionLayout(
    val dpi: Int,
    val leftPx: Int,
    val rightPx: Int,
    val heightPx: Int,
    val clientWidthPx: Int,
    val clientHeightPx: Int,
)

internal fun readAppWindowCaptionLayout(v: IntArray): WindowsAppWindowCaptionLayout? {
    if (v.size != 9 || v[0] != 1) return null
    val width = v[7]
    val height = v[8]
    val left = v[4]
    val right = v[5]
    if (v[3] !in 48..768 || width <= 0 || height <= 0 || v[6] !in 1..height ||
        left < 0 || right < 0 || left > width - right || (left == 0 && right == 0)
    ) return null
    return WindowsAppWindowCaptionLayout(v[3], left, right, v[6], width, height)
}

internal interface WindowsAppWindowBridge : StdCallLibrary {
    fun glasmio_appwindow_caption_abi(): Int
    fun glasmio_appwindow_wallpaper_geometry(owner: Pointer, geometry: IntArray, words: Int): Int
    fun glasmio_appwindow_wallpaper_source(
        owner: Pointer, metadata: IntArray, words: Int, path: Pointer, pathChars: Int,
    ): Int
    fun glasmio_appwindow_mica_open(
        owner: Pointer, child: Pointer, dark: Int, inputActive: Int,
        handle: PointerByReference, failedStage: IntByReference,
    ): Int
    fun glasmio_appwindow_mica_update(handle: Pointer, inputActive: Int)
    fun glasmio_appwindow_mica_state(handle: Pointer): Int
    fun glasmio_appwindow_mica_close(handle: Pointer)
    fun glasmio_appwindow_share(hwnd: Pointer, title: WString, text: WString, isLink: Int): Int
    fun glasmio_appwindow_caption_open(hwnd: Pointer, token: LongByReference): Int
    fun glasmio_appwindow_caption_snapshot(hwnd: Pointer, token: Long, output: IntArray, bytes: Int): Int
    fun glasmio_appwindow_caption_close(hwnd: Pointer, token: Long): Int
    fun glasmio_appwindow_caption_appearance(hwnd: Pointer, token: Long, mode: Int): Int
    fun glasmio_appwindow_caption_configure(
        hwnd: Pointer, token: Long, drag: IntArray?, dragCount: Int, pass: IntArray?, passCount: Int,
    ): Int
}

private val appWindowLog = Logger.getLogger("io.github.neoruaa.glasmio.window.appwindow")
internal fun packagedWindowsAppWindowCaption(): Path? {
    if (!System.getProperty("os.name").startsWith("Windows") ||
        System.getProperty("os.arch") !in setOf("amd64", "x86_64")
    ) return null
    val dir = System.getProperty("bell.windows.nativeDir")?.let(Path::of)
        ?: System.getProperty("compose.application.resources.dir")?.let(Path::of)?.resolve("bell-window")
        ?: return null
    if (!dir.isAbsolute || !Files.isRegularFile(dir.resolve("Microsoft.WindowsAppRuntime.Bootstrap.dll"))) {
        return null
    }
    return dir.resolve("BellCaption.dll").takeIf(Files::isRegularFile)
}

/** Whether the package includes the app-local Windows caption/bootstrap pair. */
fun hasPackagedWindowsAppWindowCaption(): Boolean = packagedWindowsAppWindowCaption() != null

internal val appWindowAbi: WindowsAppWindowBridge? by lazy {
    try {
        val path = System.getProperty("glasmio.windows.appWindowCaptionDll")
            ?: System.getenv("GLASMIO_WINDOWS_APPWINDOW_CAPTION_DLL")
        val dll = if (path != null) Path.of(path).takeIf { it.isAbsolute && Files.isRegularFile(it) }
        else packagedWindowsAppWindowCaption()
        dll?.let { Native.load(it.toString(), WindowsAppWindowBridge::class.java) }
            ?.takeIf { it.glasmio_appwindow_caption_abi() == 1 }
    } catch (error: RuntimeException) {
        appWindowLog.info("AppWindow DLL unavailable: " + error.javaClass.simpleName)
        null
    } catch (error: LinkageError) {
        appWindowLog.info("AppWindow DLL unavailable: " + error.javaClass.simpleName)
        null
    }
}

private val windowsShareAbi: WindowsAppWindowBridge? by lazy {
    // Reuse an active caption bridge; never load a second native subclass on
    // the same peer. A packaged share-only bridge needs no App SDK bootstrap.
    appWindowAbi ?: run {
        if (System.getProperty("os.arch") !in setOf("amd64", "x86_64")) return@run null
        val resource = "/glasmio-window/windows/x64/glasmio-share.dll"
        val type = WindowsAppWindowBridge::class.java
        if (type.getResource(resource) == null) return@run null
        Native.load(Native.extractFromResourcePath(resource, type.classLoader).absolutePath, type)
            .takeIf { it.glasmio_appwindow_caption_abi() == 1 }
    }
}

/** Requests the Windows system share picker; true means requested, not sent. */
suspend fun showWindowsWindowSharePicker(owner: Window, title: String, text: String, isLink: Boolean): Boolean {
    if (!System.getProperty("os.name").startsWith("Windows") || !EventQueue.isDispatchThread() ||
        !owner.isShowing || text.isBlank() || '\u0000' in text || '\u0000' in title
    ) return false
    return try {
        val hwnd = Native.getWindowPointer(owner)
        withContext(Dispatchers.IO) {
            windowsShareAbi?.glasmio_appwindow_share(hwnd, WString(title), WString(text), if (isLink) 1 else 0) == 0
        }
    } catch (_: LinkageError) {
        false // Older caption bridges do not export the optional share entry point.
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * Opt-in AppWindow title bar for a normally decorated, opaque main JFrame.
 * The native bridge queues work on the HWND-owner thread; all operations
 * here are EDT-side leases or cached snapshot reads. Null means leave the
 * operating system's unmodified title bar and the original client layout.
 * Do not use with rememberWindowsNativeCaption or HostAcrylic.
 */
@Composable
fun FrameWindowScope.rememberWindowsAppWindowCaption(enabled: Boolean): WindowsAppWindowCaptionLayout? =
    rememberWindowsAppWindowCaption(enabled, interactiveBounds = null)

/** Only [interactiveBounds] in the top client band receive input instead of window drag. */
@Composable
fun FrameWindowScope.rememberWindowsAppWindowCaption(
    enabled: Boolean,
    interactiveBounds: (() -> List<Rect>)?,
): WindowsAppWindowCaptionLayout? =
    rememberWindowsAppWindowCaption(enabled, interactiveBounds, allowSynchronousLiveResize = false)

/** This opt-in is only for a normally decorated, dedicated primary AppWindow pilot. */
@Composable
fun FrameWindowScope.rememberWindowsAppWindowCaption(
    enabled: Boolean,
    interactiveBounds: (() -> List<Rect>)?,
    allowSynchronousLiveResize: Boolean,
): WindowsAppWindowCaptionLayout? =
    rememberWindowsAppWindowCaption(enabled, interactiveBounds, allowSynchronousLiveResize, darkAppearance = null)

/** [darkAppearance] describes content under the normal system buttons, not the material/DWM theme. */
@Composable
fun FrameWindowScope.rememberWindowsAppWindowCaption(
    enabled: Boolean,
    interactiveBounds: (() -> List<Rect>)?,
    allowSynchronousLiveResize: Boolean,
    darkAppearance: Boolean?,
): WindowsAppWindowCaptionLayout? {
    val owner = window
    val liveResizePilot = remember(owner) {
        allowSynchronousLiveResize &&
            java.lang.Boolean.getBoolean("skiko.rendering.windows.direct3dSynchronousLiveResize")
    }
    var result by remember(owner, enabled) { mutableStateOf<WindowsAppWindowCaptionLayout?>(null) }
    val latestBounds = rememberUpdatedState(interactiveBounds)
    var updateRegions by remember(owner, enabled) { mutableStateOf<((CaptionInput) -> Unit)?>(null) }
    var updateAppearance by remember(owner, enabled) { mutableStateOf<((Int) -> Unit)?>(null) }
    val appearanceMode = when (darkAppearance) { null -> -1; false -> 0; true -> 1 }
    val ready = result != null
    LaunchedEffect(updateAppearance, ready, appearanceMode) {
        if (ready) updateAppearance?.invoke(appearanceMode)
    }
    LaunchedEffect(owner, enabled, interactiveBounds != null) {
        if (enabled && interactiveBounds != null) {
            snapshotFlow {
                val input = result?.let { captionInput(it, latestBounds.value?.invoke().orEmpty()) }
                updateRegions to input
            }.conflate().collect { (update, input) ->
                // Ignore off-band and subpixel layout changes before the SDK.
                // Coalesce moving controls, without idle polling or losing the final region.
                if (update != null && input != null) {
                    update(input)
                    delay(32)
                }
            }
        }
    }
    DisposableEffect(owner, enabled) {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val bridge = if (enabled && windows && !owner.isUndecorated && !owner.isTransparent) appWindowAbi else null
        if (bridge == null) {
            if (enabled && windows) appWindowLog.info("AppWindow disabled: native bridge not configured or window not normally decorated")
            onDispose { }
        } else {
            var ticket = 0L
            var pointerSubscription: WindowPointerSubscription? = null
            var hwnd: Pointer? = null
            var closed = false
            var disabledForPeer = false
            var budget = 0
            var sent: Pair<List<IntRect>, List<IntRect>>? = null
            var sentAppearance = -1
            var hasAppearance = true
            val raw = IntArray(9)
            var refresh: () -> Unit = {}
            val poll = Timer(45) { refresh() }.apply { isRepeats = true }
            val liveResizeKey = "org.jetbrains.skiko.direct3d.liveResizeAppWindowReady.v1"
            var liveResizeOwner: Long? = null

            fun markLiveResizeReady(handle: Long?) {
                if (!liveResizePilot || !EventQueue.isDispatchThread() || liveResizeOwner == handle) return
                val root = owner.rootPane
                if (handle == null) {
                    if (root.getClientProperty(liveResizeKey) == liveResizeOwner) {
                        root.putClientProperty(liveResizeKey, null)
                    }
                } else {
                    root.putClientProperty(liveResizeKey, handle)
                    // Try an ordinary frame so the redrawer can recheck its installation gates.
                    owner.repaint()
                }
                liveResizeOwner = handle
            }

            fun release() {
                poll.stop()
                pointerSubscription?.close()
                pointerSubscription = null
                markLiveResizeReady(null)
                val oldHwnd = hwnd
                val oldTicket = ticket
                ticket = 0
                hwnd = null
                sent = null
                sentAppearance = -1
                if (oldHwnd != null && oldTicket != 0L) {
                    try {
                        val rc = bridge.glasmio_appwindow_caption_close(oldHwnd, oldTicket)
                        if (rc < 0) appWindowLog.info("AppWindow close deferred to window teardown: 0x" + rc.toUInt().toString(16))
                    } catch (_: RuntimeException) {
                    } catch (_: LinkageError) {
                    }
                }
                result = null
            }

            fun fallback(message: String) {
                if (disabledForPeer) return
                disabledForPeer = true
                appWindowLog.info("AppWindow fallback: " + message)
                release()
            }

            updateRegions = applyRegions@{ input ->
                val windowHandle = hwnd ?: return@applyRegions
                if (result == null) return@applyRegions
                if (closed || disabledForPeer || !owner.isShowing ||
                    (owner.extendedState and Frame.ICONIFIED) != 0
                ) return@applyRegions
                val areas = captionRegions(input)
                if (areas == sent || (sent == null && areas.second.isEmpty())) return@applyRegions
                try {
                    val (drag, pass) = areas
                    // Only the app's client rectangles queue to the existing native HWND owner.
                    if (drag.size > 128 || pass.size > 128) {
                        fallback("caption input regions exceed the native ABI capacity")
                    } else {
                        val rc = bridge.glasmio_appwindow_caption_configure(
                            windowHandle, ticket, drag.toNativeRects(), drag.size, pass.toNativeRects(), pass.size,
                        )
                        if (rc < 0) fallback("caption input regions were rejected: 0x" + rc.toUInt().toString(16))
                        else sent = areas
                    }
                } catch (error: RuntimeException) {
                    fallback(error.javaClass.simpleName)
                } catch (error: LinkageError) {
                    fallback(error.javaClass.simpleName)
                }
            }

            updateAppearance = applyAppearance@{ mode ->
                val windowHandle = hwnd ?: return@applyAppearance
                if (closed || disabledForPeer || !hasAppearance || result == null ||
                    mode == sentAppearance
                ) return@applyAppearance
                // Optional newer DLL export; old caption binaries keep their system palette.
                try {
                    if (bridge.glasmio_appwindow_caption_appearance(windowHandle, ticket, mode) >= 0)
                        sentAppearance = mode
                } catch (_: RuntimeException) {
                    hasAppearance = false
                } catch (_: LinkageError) {
                    hasAppearance = false
                }
            }

            refresh = refresh@{
                if (closed || disabledForPeer || !owner.isDisplayable || !owner.isShowing ||
                    (owner.extendedState and Frame.ICONIFIED) != 0
                ) { poll.stop(); return@refresh }
                try {
                    val current = hwnd ?: Native.getWindowPointer(owner)
                    if (hwnd != current) {
                        release()
                        hwnd = current
                        val next = LongByReference(0)
                        val code = bridge.glasmio_appwindow_caption_open(current, next)
                        if (code < 0 || next.value == 0L) {
                            fallback("owner-thread dispatch rejected: 0x" + code.toUInt().toString(16))
                            return@refresh
                        }
                        ticket = next.value
                        budget = 70
                    }
                    --budget
                    val rc = bridge.glasmio_appwindow_caption_snapshot(current, ticket, raw, raw.size * Int.SIZE_BYTES)
                    if (rc < 0) {
                        fallback("snapshot rejected: 0x" + rc.toUInt().toString(16))
                        return@refresh
                    }
                    if (raw[0] >= 2) {
                        fallback("status=" + raw[0] + " stage=" + raw[2] + " hr=0x" + raw[1].toUInt().toString(16))
                        return@refresh
                    }
                    val measured = readAppWindowCaptionLayout(raw)
                    if (measured != null) {
                        if (result == null) appWindowLog.info("AppWindow owner accepted title bar: " + measured)
                        if (result != measured) result = measured
                        val inputs = pointerSubscription ?: pointerBridge?.let { inputBridge ->
                            WindowPointerSubscription(owner, current, ticket, inputBridge).also {
                                pointerSubscription = it
                            }
                        }
                        inputs?.refresh()
                        if (liveResizePilot) markLiveResizeReady(Pointer.nativeValue(current).takeIf { it != 0L })
                        if (budget > 3) budget = 3
                    }
                    if (budget <= 0) {
                        if (result == null) fallback("no valid native caption insets within the probe deadline")
                        else poll.stop()
                    } else if (!poll.isRunning) poll.start()
                } catch (e: RuntimeException) {
                    fallback(e.javaClass.simpleName)
                } catch (e: LinkageError) {
                    fallback(e.javaClass.simpleName)
                }
            }

            fun pulse() {
                if (closed || disabledForPeer) return
                // Try once after normal AWT peer creation, then a bounded number
                // of reads after a native layout event, never a steady poll.
                budget = if (result == null) 70 else 4
                if (!poll.isRunning) poll.start()
            }

            val component = object : ComponentAdapter() {
                override fun componentShown(e: ComponentEvent) = pulse()
                override fun componentResized(e: ComponentEvent) = pulse()
            }
            val placement = WindowStateListener { pulse() }
            val hierarchy = HierarchyListener { event ->
                if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) {
                    if (!owner.isDisplayable) {
                        release()
                        disabledForPeer = false
                    }
                    pulse()
                }
            }
            val property = PropertyChangeListener { pulse() }
            owner.addComponentListener(component)
            owner.addHierarchyListener(hierarchy)
            owner.addWindowStateListener(placement)
            owner.addPropertyChangeListener("graphicsConfiguration", property)
            owner.addPropertyChangeListener("componentOrientation", property)
            EventQueue.invokeLater { pulse() }
            onDispose {
                closed = true
                updateRegions = null
                updateAppearance = null
                owner.removePropertyChangeListener("graphicsConfiguration", property)
                owner.removePropertyChangeListener("componentOrientation", property)
                owner.removeWindowStateListener(placement)
                owner.removeHierarchyListener(hierarchy)
                owner.removeComponentListener(component)
                release()
            }
        }
    }
    return result
}


private data class CaptionInput(val band: IntRect, val holes: List<IntRect>)

private fun nonEmptyRect(left: Int, top: Int, right: Int, bottom: Int) =
    IntRect(left, top, right, bottom).takeIf { it.right > it.left && it.bottom > it.top }

private fun captionInput(layout: WindowsAppWindowCaptionLayout, bounds: List<Rect>): CaptionInput {
    val band = IntRect(layout.leftPx, 0, layout.clientWidthPx - layout.rightPx, layout.heightPx)
    val holes = bounds.mapNotNull {
        nonEmptyRect(
            maxOf(band.left, floor(it.left).toInt()), maxOf(band.top, floor(it.top).toInt()),
            minOf(band.right, ceil(it.right).toInt()), minOf(band.bottom, ceil(it.bottom).toInt()),
        )
    }.distinct().sortedWith(compareBy({ it.left }, { it.top }, { it.right }, { it.bottom }))
    return CaptionInput(band, holes)
}

// Leave native caption button columns untouched; the C ABI forbids overlap.
private fun captionRegions(input: CaptionInput): Pair<List<IntRect>, List<IntRect>> {
    val (band, pass) = input
    var drag = listOfNotNull(nonEmptyRect(band.left, band.top, band.right, band.bottom))
    for (hole in pass) {
        drag = drag.flatMap { rect ->
            val left = maxOf(rect.left, hole.left)
            val right = minOf(rect.right, hole.right)
            val top = maxOf(rect.top, hole.top)
            val bottom = minOf(rect.bottom, hole.bottom)
            if (left >= right || top >= bottom) listOf(rect) else listOfNotNull(
                nonEmptyRect(rect.left, rect.top, rect.right, top),
                nonEmptyRect(rect.left, bottom, rect.right, rect.bottom),
                nonEmptyRect(rect.left, top, left, bottom),
                nonEmptyRect(right, top, rect.right, bottom),
            )
        }
    }
    return drag to pass
}

private fun List<IntRect>.toNativeRects(): IntArray? {
    if (isEmpty()) return null
    val data = IntArray(size * 4)
    forEachIndexed { index, r ->
        val i = index * 4
        data[i] = r.left
        data[i + 1] = r.top
        data[i + 2] = r.right
        data[i + 3] = r.bottom
    }
    return data
}
