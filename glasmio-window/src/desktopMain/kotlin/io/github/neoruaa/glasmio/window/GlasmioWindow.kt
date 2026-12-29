package io.github.neoruaa.glasmio.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import io.github.neoruaa.glasmio.glass.GlasmioWindowBackdropScene
import io.github.neoruaa.glasmio.glass.WindowSceneLayer
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import java.awt.EventQueue
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Window as AwtWindow
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

/** Native compositor materials are not emulated by an in-app screenshot or a blur tint. */
enum class WindowMaterial {
    None, Mica, Acrylic, Vibrancy,
    /** Windows app-owned HostBackdrop blur/tint, separate from the stock Acrylic material. */
    HostAcrylic,
}

enum class WindowMaterialStatus {
    Disabled,
    /** Platform API accepted the native material; OS may still honor accessibility/power policy. */
    AppliedCompositorOnly,
    Unsupported,
    Failed,
}

/** Client chrome supports per-pixel transparency; System keeps the platform title bar. */
enum class WindowChrome { System, Client }

/** Capability boundary between application-owned pixels and an OS-owned material. */
data class WindowCompositionState(
    val material: WindowMaterial,
    val status: WindowMaterialStatus,
    val hasSampleableApplicationBase: Boolean = false,
) {
    val samplesApplicationLayers get() = true
    val samplesSystemMaterial get() = false
}

internal class WindowMaterialInstallation(
    val status: WindowMaterialStatus,
    val dispose: () -> Unit = {},
)

private fun installWindowMaterial(window: AwtWindow, material: WindowMaterial, dark: Boolean): WindowMaterialInstallation {
    if (material == WindowMaterial.None) return WindowMaterialInstallation(WindowMaterialStatus.Disabled)
    return try {
        when {
            System.getProperty("os.name").startsWith("Windows") -> installWindowsWindowMaterial(window, material, dark)
            System.getProperty("os.name").startsWith("Mac") -> installMacWindowMaterial(window, material, dark)
            else -> WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        }
    } catch (error: Exception) {
        WindowMaterialInstallation(WindowMaterialStatus.Failed)
    } catch (error: LinkageError) {
        WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
    }
}

private fun platformSupportsTransparentWindows() =
    !GraphicsEnvironment.isHeadless() && GraphicsEnvironment.getLocalGraphicsEnvironment()
        .defaultScreenDevice.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)

/**
 * Preflight for clients choosing whether to open their own transparent Windows frame.
 * An actual attachment still requires a transparent Direct3D SkiaLayer and can fail.
 */
fun canRequestWindowsHostAcrylic(): Boolean =
    System.getProperty("os.name").startsWith("Windows") && platformSupportsTransparentWindows() &&
        java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("win.highContrast.on") != true &&
        windowsHostAcrylicBridgeAvailable()

/**
 * Attach HostAcrylic only to this caller-owned main Compose Window. The caller
 * supplies its transparent, undecorated frame and paints an opaque fallback
 * unless the result is [WindowMaterialStatus.AppliedCompositorOnly].
 *
 * Call once in the main Window content, not from a popup or Dialog, and do
 * not combine it with a second Glasmio window material installation.
 */
@Composable
fun FrameWindowScope.rememberWindowsHostAcrylic(dark: Boolean): WindowMaterialStatus =
    rememberWindowsMainWindowMaterial(WindowMaterial.HostAcrylic, dark)

/** Apply a Windows system compositor material to one caller-owned main window. */
@Composable
fun FrameWindowScope.rememberWindowsMainWindowMaterial(
    material: WindowMaterial,
    dark: Boolean,
): WindowMaterialStatus {
    val owner = window
    var status by remember(owner, material, dark) {
        mutableStateOf(if (material == WindowMaterial.None) WindowMaterialStatus.Disabled else WindowMaterialStatus.Unsupported)
    }
    DisposableEffect(owner, material, dark) {
        // Peer and transparency need to be configured before attaching; a
        // HostBackdrop additionally verifies the actual Direct3D canvas.
        if (material == WindowMaterial.None || !System.getProperty("os.name").startsWith("Windows")) {
            onDispose { }
        } else {
            val lifecycle = WindowMaterialLifecycle(owner, material, dark, owner.isUndecorated) { status = it }
            lifecycle.start()
            onDispose { lifecycle.close() }
        }
    }
    return status
}

/**
 * Owns one Compose/Skia window. [layers] are the sampleable application planes; the optional
 * native material is the visible layer *behind* them and is never passed into Skia for sampling.
 * Use [foreground] for in-window transient UI (popups and dialogs) that needs all prior layers.
 *
 * [chrome] selects the frame for the lifetime of this window. To change it, recreate the window.
 * [material] and [dark] may be changed without replacing the window peer. On unsupported platforms
 * and while a peer is pending, [fallbackBackground] is visible and is included in glass sampling.
 * [sampleableBase] may draw an application-owned image/shader or other Compose content as the lowest
 * app plane. Both glass and progressive blur sample that base mixed with preceding app content,
 * independently of the optional, non-sampleable system material underneath.
 */
@Composable
fun GlasmioWindow(
    onCloseRequest: () -> Unit,
    title: String,
    layers: List<WindowSceneLayer>,
    modifier: Modifier = Modifier,
    state: WindowState = rememberWindowState(),
    chrome: WindowChrome = WindowChrome.Client,
    material: WindowMaterial = WindowMaterial.None,
    dark: Boolean = false,
    visible: Boolean = true,
    resizable: Boolean = true,
    fallbackBackground: Color = if (dark) Color(0xFF24252A) else Color(0xFFF3F3F5),
    onCompositionState: (WindowCompositionState) -> Unit = {},
    titleBar: (@Composable FrameWindowScope.() -> Unit)? = null,
    sampleableBase: (@Composable BoxScope.() -> Unit)? = null,
    foreground: @Composable BoxScope.(Backdrop) -> Unit = {},
) {
    val transparent = chrome == WindowChrome.Client && remember { platformSupportsTransparentWindows() }
    val close by rememberUpdatedState(onCloseRequest)
    Window(
        onCloseRequest = { close() },
        state = state,
        visible = visible,
        title = title,
        undecorated = chrome == WindowChrome.Client,
        transparent = transparent,
        resizable = resizable,
    ) {
        var materialStatus by remember(window, material, dark, transparent) {
            mutableStateOf(if (material == WindowMaterial.None) WindowMaterialStatus.Disabled else WindowMaterialStatus.Unsupported)
        }
        val notify by rememberUpdatedState(onCompositionState)
        val reportedState = WindowCompositionState(material, materialStatus, sampleableBase != null)
        LaunchedEffect(reportedState) { notify(reportedState) }
        val currentWindow = window
        DisposableEffect(currentWindow, material, dark, transparent) {
            val lifecycle = WindowMaterialLifecycle(currentWindow, material, dark, transparent) { status ->
                materialStatus = status
            }
            lifecycle.start()
            onDispose { lifecycle.close() }
        }
        val background = if (materialStatus == WindowMaterialStatus.AppliedCompositorOnly) Color.Transparent else fallbackBackground
        // Include the fallback in the *same* source graph as application content. On a
        // composited window leave its alpha zero: do not feed representative OS colors.
        val planes = buildList {
            if (background.alpha > 0f) add(WindowSceneLayer(BasePlane) {
                Box(Modifier.fillMaxSize().background(background))
            })
            if (sampleableBase != null) add(WindowSceneLayer(ApplicationBasePlane, sampleableBase))
            addAll(layers)
            if (chrome == WindowChrome.Client) add(WindowSceneLayer(ChromePlane) {
                if (titleBar != null) titleBar()
                else ClientTitleBar(title, state, resizable) { close() }
            })
        }
        GlasmioWindowBackdropScene(
            layers = planes,
            modifier = modifier.fillMaxSize(),
            baseBackdrop = emptyBackdrop(),
            foreground = foreground,
        )
    }
}

private object BasePlane
private object ApplicationBasePlane
private object ChromePlane

@Composable
private fun FrameWindowScope.ClientTitleBar(title: String, state: WindowState, resizable: Boolean, close: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(40.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindowDraggableArea(Modifier.weight(1f).height(40.dp)) {
            Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                Text(title, maxLines = 1)
            }
        }
        TextButton(onClick = { state.isMinimized = true }) { Text("Minimize") }
        if (resizable) TextButton(onClick = {
            state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
        }) { Text(if (state.placement == WindowPlacement.Maximized) "Restore" else "Maximize") }
        TextButton(onClick = close) { Text("Close") }
    }
}

/** Await peer creation, bind once, and remove the native installation before releasing the peer. */
internal class WindowMaterialLifecycle(
    private val window: AwtWindow,
    private val material: WindowMaterial,
    private val dark: Boolean,
    private val transparent: Boolean,
    private val install: (AwtWindow, WindowMaterial, Boolean) -> WindowMaterialInstallation = ::installWindowMaterial,
    private val onStatus: (WindowMaterialStatus) -> Unit,
) {
    private var closed = false
    private var installation: WindowMaterialInstallation? = null
    private var updateQueued = false
    private val displayability = HierarchyListener { event ->
        val relevance = (HierarchyEvent.DISPLAYABILITY_CHANGED or HierarchyEvent.SHOWING_CHANGED).toLong()
        if ((event.changeFlags and relevance) != 0L) {
            if (!window.isDisplayable) {
                clearInstallation()
                onStatus(WindowMaterialStatus.Unsupported)
            } else if (window.isShowing && installation?.status == WindowMaterialStatus.Failed) clearInstallation()
            scheduleUpdate()
        }
    }

    private fun clearInstallation() {
        val current = installation
        installation = null
        current?.dispose?.invoke()
    }

    private fun scheduleUpdate() {
        if (closed || updateQueued) return
        updateQueued = true
        EventQueue.invokeLater {
            updateQueued = false
            update()
        }
    }

    fun start() {
        window.addHierarchyListener(displayability)
        // Compose's peer/renderer and alpha mode are configured after its initial content.
        // Schedule past that turn; also retry upon subsequent peer replacement.
        scheduleUpdate()
    }

    private fun update() {
        if (closed) return
        if (!window.isDisplayable) {
            clearInstallation()
            return
        }
        if (installation != null) return
        val result = if (!transparent && material != WindowMaterial.None) {
            WindowMaterialInstallation(WindowMaterialStatus.Unsupported)
        } else install(window, material, dark)
        installation = result
        onStatus(result.status)
    }

    fun close() {
        closed = true
        window.removeHierarchyListener(displayability)
        clearInstallation()
    }
}
