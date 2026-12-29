// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import org.jetbrains.skiko.GraphicsApi
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.logging.Logger
import javax.swing.Timer

private val controllerLog = Logger.getLogger("io.github.neoruaa.glasmio.window.childMica")
private val stages = listOf("none", "ownership", "runtime", "dispatcher", "supported",
    "compositor", "lower-target", "window-id", "controller", "set-target", "configuration")

internal fun installWindowsMicaControllerOnSkiaChild(
    owner: Window,
    material: WindowMaterial,
    dark: Boolean,
): WindowMaterialInstallation {
    check(material == WindowMaterial.Mica)
    if (!EventQueue.isDispatchThread() || !owner.isDisplayable) {
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    val skia = owner.skiaLayers().singleOrNull { layer ->
        val status = layer.getClientProperty(ChildCompositionStatus) as? Long ?: return@singleOrNull false
        layer.isDisplayable && layer.transparency && layer.renderApi == GraphicsApi.DIRECT3D &&
            ((status ushr 48) and 3L) == 3L && ((status ushr 40) and 0xffL) == 1L && status.toInt() >= 0
    } ?: return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    val bridge = appWindowAbi ?: return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    val outcome = try {
        val hwnd = Native.getWindowPointer(owner)
        val child = skia.contentHandle
        if (child == 0L || child == Pointer.nativeValue(hwnd)) {
            return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        }
        val result = PointerByReference()
        val stage = IntByReference()
        val status = bridge.glasmio_appwindow_mica_open(
            hwnd, Pointer(child), if (dark) 1 else 0, if (owner.isActive) 1 else 0, result, stage,
        )
        if (status < 0 || result.value == null) {
            controllerLog.info("System Mica target rejected: " +
                "stage=${stages.getOrElse(stage.value) { stage.value.toString() }} " +
                "hr=0x${status.toUInt().toString(16)}")
            return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        }
        result.value
    } catch (_: LinkageError) {
        controllerLog.info("System Mica target: the app-local bridge has no material export")
        return WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    } catch (_: RuntimeException) {
        controllerLog.info("System Mica target: native bridge error")
        return WindowMaterialInstallation(WindowMaterialStatus.Failed)
    }
    var lastState = Int.MIN_VALUE
    fun report() {
        val state = bridge.glasmio_appwindow_mica_state(outcome)
        if (state == lastState) return
        lastState = state
        controllerLog.info("System Mica on lower Skiko target: state=" + when (state) {
            0 -> "Active"
            1 -> "Fallback"
            2 -> "HighContrast"
            else -> "Unknown($state)"
        } + " appDark=$dark active=${owner.isActive}")
    }
    val delayedState = Timer(300) { report() }.also { it.isRepeats = false }
    val focus = object : WindowAdapter() {
        override fun windowActivated(event: WindowEvent) = update(true)
        override fun windowDeactivated(event: WindowEvent) = update(false)
        private fun update(inputActive: Boolean) {
            bridge.glasmio_appwindow_mica_update(outcome, if (inputActive) 1 else 0)
            delayedState.restart()
        }
    }
    owner.addWindowListener(focus)
    report()
    delayedState.start()
    return WindowMaterialInstallation(WindowMaterialStatus.AppliedCompositorOnly) {
        delayedState.stop()
        owner.removeWindowListener(focus)
        bridge.glasmio_appwindow_mica_close(outcome)
    }
}
