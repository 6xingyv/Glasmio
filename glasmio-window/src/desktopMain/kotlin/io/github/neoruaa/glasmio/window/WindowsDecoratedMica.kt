// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.FrameWindowScope
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayer
import java.awt.AlphaComposite
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.EventQueue
import java.awt.Toolkit
import java.beans.PropertyChangeListener
import java.util.logging.Logger
import javax.swing.JComponent
import javax.swing.JPanel

private const val HighContrast = "win.highContrast.on"
internal const val ChildCompositionStatus = "org.jetbrains.skiko.direct3d.compositionStatus.v1"
private val micaLog = Logger.getLogger("io.github.neoruaa.glasmio.window.decoratedMica")

/** Premultiplied content and a normally decorated owner are separate surfaces. */
class WindowsDecoratedMicaSurface {
    private var verifiedChildAlpha by mutableStateOf(false)
    internal val hasVerifiedChildAlpha: Boolean get() = verifiedChildAlpha

    /** Invoke from SwingWindow.init, before AWT creates the peer and Skiko chooses its swap chain. */
    fun prepare(owner: ComposeWindow) {
        if (!System.getProperty("os.name", "").startsWith("Windows 11") ||
            !EventQueue.isDispatchThread() || owner.isDisplayable || owner.isUndecorated ||
            owner.isTransparent || Toolkit.getDefaultToolkit().getDesktopProperty(HighContrast) == true
        ) return
        val layer = owner.skiaLayers().singleOrNull() ?: return
        // Do not set ComposeWindow.isTransparent: AWT only permits that on undecorated
        // frames. Alpha belongs to the child DirectComposition swap chain.
        owner.background = Color.BLACK
        owner.rootPane.isOpaque = false
        layer.background = Color(0, 0, 0, 0)
        layer.transparency = true
        // Merely marking the original Swing pane nonopaque leaves pixels from
        // the AWT owner behind our premultiplied DirectComposition child.
        val originalContent = owner.contentPane
        (originalContent as? JComponent)?.isOpaque = false
        owner.contentPane = MicaClearContentPane().also {
            it.name = originalContent.name
            it.add(originalContent, BorderLayout.CENTER)
        }
        // The stock Skiko JAR does not supply the property. That is unsupported,
        // not evidence of a transparent child, and must retain app-painted fills.
        var previous: Long? = null
        fun updateFromSkia() {
            val status = layer.getClientProperty(ChildCompositionStatus) as? Long
            val requested = status != null && ((status ushr 49) and 1L) != 0L
            val committed = status != null && ((status ushr 48) and 1L) != 0L
            val alphaMode = status?.let { (it ushr 40) and 0xffL }
            val hresult = status?.toInt() ?: 0
            verifiedChildAlpha = layer.transparency && layer.renderApi == GraphicsApi.DIRECT3D &&
                requested && committed && alphaMode == 1L && hresult >= 0
            if (status != previous && status != null && requested) {
                val stage = ((status ushr 32) and 0xffL).toInt()
                micaLog.info("Skiko child: committed=$committed alphaMode=$alphaMode " +
                    "stage=$stage hr=0x${hresult.toUInt().toString(16)}")
            }
            previous = status
        }
        fun rendererChanged() {
            if (EventQueue.isDispatchThread()) updateFromSkia() else EventQueue.invokeLater { updateFromSkia() }
        }
        // The listeners are owned by this layer and live exactly as long as its window.
        layer.addPropertyChangeListener(ChildCompositionStatus) { rendererChanged() }
        layer.onStateChanged(SkiaLayer.PropertyKind.Renderer) { rendererChanged() }
        rendererChanged()
    }
}

/**
 * Enable the documented Windows 11 main-window backdrop on the existing owner HWND.
 * Status describes API acceptance, not visibility through unrelated app pixels.
 */
@Composable
fun FrameWindowScope.rememberWindowsDecoratedMica(
    surface: WindowsDecoratedMicaSurface,
    enabled: Boolean,
    dark: Boolean,
): WindowMaterialStatus {
    val owner = window
    val eligible = enabled && surface.hasVerifiedChildAlpha
    var highContrast by remember(owner) { mutableStateOf(false) }
    DisposableEffect(owner, eligible) {
        if (!eligible) onDispose { }
        else {
            val toolkit = Toolkit.getDefaultToolkit()
            fun read() { highContrast = toolkit.getDesktopProperty(HighContrast) == true }
            val listener = PropertyChangeListener {
                if (EventQueue.isDispatchThread()) read() else EventQueue.invokeLater { read() }
            }
            read()
            toolkit.addPropertyChangeListener(HighContrast, listener)
            onDispose { toolkit.removePropertyChangeListener(HighContrast, listener) }
        }
    }
    var status by remember(owner, eligible, highContrast, dark) {
        mutableStateOf(WindowMaterialStatus.Disabled)
    }
    DisposableEffect(owner, eligible, highContrast, dark) {
        if (!eligible || highContrast) onDispose { }
        else {
            val session = WindowMaterialLifecycle(
                owner, WindowMaterial.Mica, dark, transparent = true, install = ::installWindowsMicaControllerOnSkiaChild,
            ) {
                status = it
                micaLog.info("Child MicaController: $it; appDark=$dark; child DXGI alpha and DComp commit confirmed")
            }
            session.start()
            onDispose { session.close() }
        }
    }
    return status
}


// The SRC clear is adapted from MayakaApps ComposeWindowStyler (Apache-2.0),
// Copyright 2022-2025 MayakaApps. Keep the original Compose content pane and
// its children together; only the wrapper owns the alpha clear.
private class MicaClearContentPane : JPanel(BorderLayout()) {
    init {
        isOpaque = false
        background = Color(0, 0, 0, 0)
    }

    override fun paint(graphics: Graphics) {
        val clear = graphics.create()
        try {
            if (clear is Graphics2D) {
                clear.composite = AlphaComposite.Src
                clear.color = background
                clear.fillRect(0, 0, width, height)
            }
        } finally {
            clear.dispose()
        }
        super.paint(graphics)
    }
}
