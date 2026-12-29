package io.github.neoruaa.glasmio.window

import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.Window

// Documented since Windows 11 build 22621. Deliberately do not use the old
// undocumented Mica and SetWindowCompositionAttribute flags.
internal const val DWM_BACKDROP_TYPE = 38
internal const val DWM_IMMERSIVE_DARK_MODE = 20
// Documented with Windows 11 24H2. The AWT owner's GDI redirection surface
// ignores alpha by default, even with an alpha-enabled Skiko child.
private const val DWM_REDIRECTION_BITMAP_ALPHA = 39
private const val DWMSBT_MAINWINDOW = 2
private const val DWMSBT_TRANSIENTWINDOW = 3

internal fun installWindowsWindowMaterial(
    window: Window,
    material: WindowMaterial,
    dark: Boolean,
): WindowMaterialInstallation {
    when (material) {
        WindowMaterial.None -> return WindowMaterialInstallation(WindowMaterialStatus.Disabled)
        WindowMaterial.Vibrancy -> return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        else -> Unit
    }
    if (!EventQueue.isDispatchThread() || !window.isDisplayable) {
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    return try {
        if (!Platform.isWindows() || Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on") == true) {
            return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        }
        val hwnd = Native.getWindowPointer(window)
        val api = Win32Dwm.api
        val composition = IntByReference()
        if (api.DwmIsCompositionEnabled(composition) < 0 || composition.value == 0) {
            return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        }
        val windowAlive = {
            window.isDisplayable && EventQueue.isDispatchThread() &&
                nativeCall { Native.getWindowPointer(window) == hwnd } == true
        }
        val attributes = object : DwmAttributes {
            override fun read(attribute: Int): Int? {
                val out = IntByReference()
                return if (api.DwmGetWindowAttribute(hwnd, attribute, out, Int.SIZE_BYTES) >= 0) out.value else null
            }
            override fun write(attribute: Int, value: Int): Boolean =
                api.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), Int.SIZE_BYTES) >= 0
        }
        if (material == WindowMaterial.HostAcrylic) {
            installWindowsHostAcrylic(window, hwnd, dark, windowAlive, attributes)
        } else {
            installDwmAttributes(material, dark, windowAlive, attributes)
        }
    } catch (_: LinkageError) {
        WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    } catch (_: RuntimeException) {
        WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
}

internal interface DwmAttributes {
    fun read(attribute: Int): Int?
    fun write(attribute: Int, value: Int): Boolean
}

internal fun installDwmAttributes(
    material: WindowMaterial,
    dark: Boolean,
    windowAlive: () -> Boolean,
    attributes: DwmAttributes,
): WindowMaterialInstallation {
    val requested = when (material) {
        WindowMaterial.Mica -> DWMSBT_MAINWINDOW
        WindowMaterial.Acrylic -> DWMSBT_TRANSIENTWINDOW
        WindowMaterial.None -> return WindowMaterialInstallation(WindowMaterialStatus.Disabled)
        WindowMaterial.Vibrancy, WindowMaterial.HostAcrylic ->
            return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    }
    val previous = nativeCall { attributes.read(DWM_BACKDROP_TYPE) }
        ?: return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    val previousDark = nativeCall { attributes.read(DWM_IMMERSIVE_DARK_MODE) }
    val requestedDark = if (dark) 1 else 0
    val changedDark = previousDark != null && previousDark != requestedDark &&
        nativeCall { attributes.write(DWM_IMMERSIVE_DARK_MODE, requestedDark) } == true
    val changed = previous != requested
    val accepted = !changed || nativeCall { attributes.write(DWM_BACKDROP_TYPE, requested) } == true
    if (!accepted || nativeCall { attributes.read(DWM_BACKDROP_TYPE) } != requested) {
        if (changed && accepted) nativeCall { attributes.write(DWM_BACKDROP_TYPE, previous) }
        if (changedDark) nativeCall { attributes.write(DWM_IMMERSIVE_DARK_MODE, checkNotNull(previousDark)) }
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    var disposed = false
    return WindowMaterialInstallation(WindowMaterialStatus.AppliedCompositorOnly) {
        // No window recreation, resize listener, HWND styles or swap-chain changes.
        // Restore only attributes still owned by us and only on the original peer.
        if (!disposed && windowAlive()) {
            disposed = true
            if (changed && nativeCall { attributes.read(DWM_BACKDROP_TYPE) } == requested) {
                nativeCall { attributes.write(DWM_BACKDROP_TYPE, previous) }
            }
            if (changedDark && nativeCall { attributes.read(DWM_IMMERSIVE_DARK_MODE) } == requestedDark) {
                nativeCall { attributes.write(DWM_IMMERSIVE_DARK_MODE, checkNotNull(previousDark)) }
            }
        }
    }
}

private inline fun <T> nativeCall(call: () -> T): T? = try {
    call()
} catch (_: RuntimeException) {
    null
} catch (_: LinkageError) {
    null
}

private interface Win32Dwm : StdCallLibrary {
    fun DwmExtendFrameIntoClientArea(hwnd: Pointer, margins: WindowFrameMargins): Int
    fun DwmIsCompositionEnabled(enabled: IntByReference): Int
    fun DwmGetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
    fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int

    companion object {
        val api: Win32Dwm by lazy { Native.load("dwmapi", Win32Dwm::class.java) }
    }
}


@Structure.FieldOrder("left", "right", "top", "bottom")
internal class WindowFrameMargins(inset: Int = 0) : Structure() {
    @JvmField var left = inset
    @JvmField var right = inset
    @JvmField var top = inset
    @JvmField var bottom = inset
}

/** Only our normally decorated main window owns these margins. Never used by HostAcrylic. */
internal fun installWindowsDecoratedMica(
    window: Window,
    material: WindowMaterial,
    dark: Boolean,
): WindowMaterialInstallation {
    check(material == WindowMaterial.Mica)
    val installation = installWindowsWindowMaterial(window, material, dark)
    if (installation.status != WindowMaterialStatus.AppliedCompositorOnly) return installation
    val hwnd = nativeCall { Native.getWindowPointer(window) }
    val darkMode = IntByReference()
    val modeMatches = hwnd != null && nativeCall {
        Win32Dwm.api.DwmGetWindowAttribute(hwnd, DWM_IMMERSIVE_DARK_MODE, darkMode, Int.SIZE_BYTES) >= 0 &&
            (darkMode.value != 0) == dark
    } == true
    if (hwnd == null || !modeMatches) {
        installation.dispose()
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    // This is Bell's own decorated top-level window. Its alpha-clear Swing
    // pane and separate premultiplied Compose content are already prepared.
    // The documented attribute is set-only: the default false applies again
    // on release; no other app/window or older legacy material path is changed.
    val alphaReady = nativeCall {
        Win32Dwm.api.DwmSetWindowAttribute(
            hwnd, DWM_REDIRECTION_BITMAP_ALPHA, IntByReference(1), Int.SIZE_BYTES,
        ) >= 0
    } == true
    if (!alphaReady) {
        installation.dispose()
        return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    }
    if (nativeCall { Win32Dwm.api.DwmExtendFrameIntoClientArea(hwnd, WindowFrameMargins(-1)) >= 0 } != true) {
        nativeCall {
            Win32Dwm.api.DwmSetWindowAttribute(hwnd, DWM_REDIRECTION_BITMAP_ALPHA, IntByReference(), Int.SIZE_BYTES)
        }
        installation.dispose()
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    window.repaint()
    return WindowMaterialInstallation(WindowMaterialStatus.AppliedCompositorOnly) {
        if (window.isDisplayable && nativeCall { Native.getWindowPointer(window) == hwnd } == true) {
            nativeCall { Win32Dwm.api.DwmExtendFrameIntoClientArea(hwnd, WindowFrameMargins()) }
            nativeCall {
                Win32Dwm.api.DwmSetWindowAttribute(hwnd, DWM_REDIRECTION_BITMAP_ALPHA, IntByReference(), Int.SIZE_BYTES)
            }
        }
        installation.dispose()
    }
}
