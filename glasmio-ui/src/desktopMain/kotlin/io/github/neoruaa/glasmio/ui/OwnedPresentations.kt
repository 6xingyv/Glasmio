/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@file:Suppress("DEPRECATION")

package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.awt.RenderSettings
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextInputService
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.popup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.neoruaa.glasmio.glass.LocalOwnedSelectorVirtualRoot
import io.github.neoruaa.glasmio.glass.LocalWindowsOwnedPlainSelector
import java.awt.AWTEvent
import java.awt.Color
import java.awt.Component
import java.awt.Frame
import java.awt.GraphicsDevice.WindowTranslucency
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JDialog
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private val warnedUnavailableAnchoredPresentation = AtomicBoolean(false)
internal val LocalConfirmCompactSelectorBounds = staticCompositionLocalOf<((Rect, Rect) -> Boolean)?> { null }
private val LocalOwnedAnchoredPopupCrop = staticCompositionLocalOf<OwnedSelectorCrop?> { null }

@Composable
private fun independentWindowsOwner(): Window? {
    if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return null
    if (System.getProperty("glasmio.windows.ownedPresentation", "true").equals("false", true)) return null
    return LocalAwtWindow.current
}

/**
 * Compose Desktop WINDOW layers currently hardcode a transparent native Skia peer.
 * Windows can fail in that child's D3D swap chain while the main D3D window is healthy.
 * Keep the owned HWND and use only a SwingGraphics ComposePanel in the child.
 */
@Composable
internal fun GlasmioPlatformPopup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: (() -> Unit)?,
    properties: PopupProperties,
    compactSelectorPreflight: CompactSelectorPreflight? = null,
    fitAnchoredWindow: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (mountInWindowPopup(popupPositionProvider, onDismissRequest, properties, content)) return
    val owner = independentWindowsOwner()
    if (owner == null) {
        Popup(popupPositionProvider, onDismissRequest, properties, content)
        return
    }
    val device = owner.graphicsConfiguration.device
    if (!canHostAnchoredOwnedPresentation(
            device.isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSLUCENT),
            device.isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSPARENT),
        )
    ) {
        // A full-owner opaque rectangle is not an anchored surface. Do not open it.
        // The owning control gets its ordinary dismissal callback, asynchronously.
        val dismiss = rememberUpdatedState(onDismissRequest)
        DisposableEffect(owner) {
            var mounted = true
            SwingUtilities.invokeLater {
                if (mounted) {
                    if (warnedUnavailableAnchoredPresentation.compareAndSet(false, true)) {
                        System.getLogger("GlasmioOwnedPresentation").log(
                            System.Logger.Level.WARNING, "Anchored presentation unavailable: no native translucency or shape",
                        )
                    }
                    dismiss.value?.invoke()
                }
            }
            onDispose { mounted = false }
        }
        return
    }
    val anchor = remember { mutableStateOf(IntRect(0, 0, 0, 0)) }
    Layout({}, Modifier.onGloballyPositioned { coordinates ->
        val parent = coordinates.parentLayoutCoordinates ?: coordinates
        val b = parent.boundsInWindow(clipBounds = false)
        if (b.left.isFinite() && b.top.isFinite() && b.right.isFinite() && b.bottom.isFinite()) {
            anchor.value = IntRect(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
        }
    }) { _, _ -> layout(0, 0) {} }
    OwnedPresentation(
        owner, properties.focusable, properties.dismissOnBackPress, properties.dismissOnClickOutside,
        onDismissRequest, dialog = false, compactSelectorPreflight = compactSelectorPreflight,
        fitAnchoredWindow = fitAnchoredWindow,
    ) { setHitRegion, maximizedContent ->
        val anchoredCrop = LocalOwnedAnchoredPopupCrop.current
        Layout(
            content,
            Modifier.fillMaxSize().semantics { popup() },
        ) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val viewport = anchoredCrop?.viewport ?: IntSize(width, height)
            // Keep menu geometry in owner coordinates even when the native peer
            // is clipped or compact, then map it into that peer for hit testing.
            val inner = Constraints(maxWidth = viewport.width, maxHeight = viewport.height)
            val placeables = children.map { it.measure(inner) }
            val contentSize = IntSize(
                placeables.maxOfOrNull { it.width } ?: 0,
                placeables.maxOfOrNull { it.height } ?: 0,
            )
            val nativeOrigin = anchoredCrop?.origin ?: IntOffset.Zero
            val requested = popupPositionProvider.calculatePosition(anchor.value, viewport, layoutDirection, contentSize)
            val position = anchoredOwnedPosition(
                requested, contentSize, viewport, true, maximizedContent(viewport),
            )
            layout(width, height) {
                placeables.forEach { it.place(position.x - nativeOrigin.x, position.y - nativeOrigin.y) }
                setHitRegion(IntRect(position, contentSize), viewport)
            }
        }
    }
}

@Composable
internal fun GlasmioPlatformDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties,
    content: @Composable () -> Unit,
) {
    val hostAnchoredContent = usesInWindowPopup()
    val dialogContent: @Composable () -> Unit = {
        // Keep the already requested dialog; its controls need a portal in that
        // scene, not in the main window behind the modal.
        if (hostAnchoredContent) GlasmioInWindowPopupHost(content) else content()
    }
    val owner = independentWindowsOwner()
    if (owner == null) {
        Dialog(onDismissRequest, properties, dialogContent)
        return
    }
    // Glasmio's alerts/sheets own their dim layer, insets and dismiss surface.
    OwnedPresentation(owner, true, properties.dismissOnBackPress, false, onDismissRequest, dialog = true) { _, _ ->
        Box(Modifier.fillMaxSize().semantics { dialog() }) { dialogContent() }
    }
}

@Composable
private fun OwnedPresentation(
    owner: Window,
    focusable: Boolean,
    escapeDismisses: Boolean,
    outsideDismisses: Boolean,
    onDismiss: (() -> Unit)?,
    dialog: Boolean,
    compactSelectorPreflight: CompactSelectorPreflight? = null,
    fitAnchoredWindow: Boolean = false,
    content: @Composable ((IntRect, IntSize) -> Unit, (IntSize) -> IntRect?) -> Unit,
) {
    val hostContext = rememberUpdatedState(currentCompositionLocalContext)
    val plainSelector = rememberUpdatedState(!dialog && LocalGlasmioPreferCompactOwnedSelector.current)
    val latestContent = rememberUpdatedState(content)
    val latestDismiss = rememberUpdatedState(onDismiss)
    val viewport = (owner as? RootPaneContainer)?.contentPane ?: owner
    val host = remember(owner, viewport, dialog) {
        OwnedSwingSurface(owner, viewport, dialog, compactSelectorPreflight, fitAnchoredWindow) {
            latestDismiss.value?.invoke()
        }
    }
    SideEffect {
        host.updateInput(focusable, escapeDismisses, outsideDismisses)
    }
    DisposableEffect(host) {
        host.updateInput(focusable, escapeDismisses, outsideDismisses)
        val confirm = if (host.mayUseCompactSelector) host::confirmMeasuredSelector else null
        host.panel.setContent {
            // Carry app theme/resources into the second scene, not its IME, focus or window plumbing.
            val childDensity = LocalDensity.current
            val childWindowInfo = LocalWindowInfo.current
            val childFocus = LocalFocusManager.current
            val childClipboard = LocalClipboard.current
            val childInputMode = LocalInputModeManager.current
            val childTextInput = LocalTextInputService.current
            val childKeyboard = LocalSoftwareKeyboardController.current
            val childAccessibility = LocalAccessibilityManager.current
            val childViewConfiguration = LocalViewConfiguration.current
            val virtualRoot = remember {
                if (!host.mayUseCompactSelector) null else mutableStateOf<LayoutCoordinates?>(null)
            }
            val readVirtualRoot = remember(virtualRoot) { virtualRoot?.let { state -> { state.value } } }
            val windowInfo = if (!host.usesVirtualViewport) childWindowInfo else remember(childWindowInfo, childDensity) {
                object : WindowInfo by childWindowInfo {
                    override val containerSize: IntSize
                        get() = host.compactCrop?.value?.viewport ?: childWindowInfo.containerSize
                    override val containerDpSize: DpSize
                        get() = host.compactCrop?.value?.let {
                            with(childDensity) { DpSize(it.viewport.width.toDp(), it.viewport.height.toDp()) }
                        } ?: childWindowInfo.containerDpSize
                }
            }
            CompositionLocalProvider(hostContext.value) {
                CompositionLocalProvider(
                    LocalAwtWindow provides host.window,
                    LocalWindowInfo provides windowInfo,
                    LocalDensity provides childDensity,
                    LocalFocusManager provides childFocus,
                    LocalClipboard provides childClipboard,
                    LocalInputModeManager provides childInputMode,
                    LocalTextInputService provides childTextInput,
                    LocalSoftwareKeyboardController provides childKeyboard,
                    LocalAccessibilityManager provides childAccessibility,
                    LocalViewConfiguration provides childViewConfiguration,
                    LocalConfirmCompactSelectorBounds provides confirm,
                    LocalOwnedSelectorVirtualRoot provides readVirtualRoot,
                    LocalOwnedAnchoredPopupCrop provides host.anchoredPopupCrop,
                    LocalWindowsOwnedPlainSelector provides plainSelector.value,
                ) {
                    val focusTarget = remember { FocusRequester() }
                    val hasDescendantFocus = remember { mutableStateOf(false) }
                    LaunchedEffect(focusable) {
                        if (focusable) {
                            withFrameNanos { }
                            SwingUtilities.invokeLater {
                                if (host.mayTakeFocus() && !hasDescendantFocus.value) {
                                    host.panel.requestFocusInWindow()
                                    focusTarget.requestFocus()
                                }
                            }
                        }
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .focusRequester(focusTarget)
                            .onFocusChanged { hasDescendantFocus.value = it.hasFocus }
                            // Normal Compose bubbling: focused text or a nested popup goes first.
                            .onKeyEvent { event ->
                                if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                                    host.handleUnhandledEscape()
                                } else false
                            }
                            .focusable(enabled = focusable),
                    ) {
                        if (!host.mayUseCompactSelector) {
                            latestContent.value(host::queueHitRegion, host::maximizedContentBounds)
                        } else {
                            // Native backing is small, but menu layout and backdrop lookups
                            // still use the entire original logical owner client viewport.
                            Layout(content = {
                                Box(Modifier.fillMaxSize().onGloballyPositioned { virtualRoot?.value = it }) {
                                    latestContent.value(host::queueHitRegion, host::maximizedContentBounds)
                                }
                            }) { children, constraints ->
                                val crop = host.compactCrop?.value
                                val logical = crop?.let { Constraints.fixed(it.viewport.width, it.viewport.height) } ?: constraints
                                val measured = children.map { it.measure(logical) }
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    val origin = crop?.origin ?: IntOffset.Zero
                                    measured.forEach { it.place(-origin.x, -origin.y) }
                                }
                            }
                        }
                    }
                }
            }
        }
        try {
            host.attach()
        } catch (failure: RuntimeException) {
            // A failed native attach must not leave an AWT listener or a partial child.
            host.close()
            throw failure
        }
        onDispose { host.close() }
    }
}

private class OwnedSwingSurface(
    private val owner: Window,
    private val viewport: Component,
    private val dialog: Boolean,
    private val preflight: CompactSelectorPreflight?,
    fitAnchoredWindow: Boolean,
    private val dismiss: () -> Unit,
) {
    private val device = owner.graphicsConfiguration.device
    private val ownerFrame = generateSequence(owner) { it.owner }.filterIsInstance<Frame>().firstOrNull()
    private val transparent = device.isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSLUCENT)
    private val canSetShape = device.isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSPARENT)
    private val clear = Color(0, 0, 0, 0)
    val mayUseCompactSelector = preflight != null && !dialog && transparent
    private val fitsAnchor = fitAnchoredWindow && !dialog && transparent
    val usesVirtualViewport = !dialog
    val compactCrop = if (usesVirtualViewport) mutableStateOf<OwnedSelectorCrop?>(null) else null
    val anchoredPopupCrop: OwnedSelectorCrop? get() = if (!mayUseCompactSelector) compactCrop?.value else null
    private var geometry: OwnedPopupWorkArea? = null
    private var preflightApplied = false
    private var compactFallbackPosted = false
    private val ownerMonitorChanged = PropertyChangeListener {
        if (compactCrop?.value?.nativeWorkArea != null && mayUseCompactSelector) dismissLater()
        else alignWithOwner()
    }
    val panel = ComposePanel(renderSettings = RenderSettings.SwingGraphics()).apply {
        isDisposeOnRemove = false
        if (transparent) {
            isOpaque = false
            background = clear
        }
    }
    val window = JDialog(owner).apply {
        isUndecorated = true
        isResizable = false
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        if (transparent) background = clear
        contentPane = panel
        // Avoid briefly intercepting the entire host before anchored content is measured.
        if (!dialog && !transparent && canSetShape) shape = Rectangle(0, 0, 1, 1)
    }
    private val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
    private val lifecycle = OwnedPresentationLifecycle { action -> SwingUtilities.invokeLater { action() } }
    private var savedOwnerFocus: Component? = null
    private var dismissOnEscape = false
    private var dismissOutside = false
    private var queuedRegion: Pair<IntRect, IntSize>? = null
    private var appliedRegion: Pair<IntRect, IntSize>? = null
    private var regionPosted = false
    private var focusable = true

    private val ownerBounds = object : ComponentAdapter() {
        override fun componentMoved(e: ComponentEvent) = alignWithOwner()
        override fun componentResized(e: ComponentEvent) = alignWithOwner()
        override fun componentShown(e: ComponentEvent) = alignWithOwner()
        override fun componentHidden(e: ComponentEvent) = alignWithOwner()
    }
    private val hierarchy = HierarchyListener { e ->
        if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) alignWithOwner()
    }
    private val ownerEvents = object : WindowAdapter() {
        override fun windowClosed(e: WindowEvent) = close()
        override fun windowIconified(e: WindowEvent) { window.isVisible = false }
        override fun windowDeiconified(e: WindowEvent) = alignWithOwner()
        override fun windowStateChanged(e: WindowEvent) = alignWithOwner()
    }
    private val childEvents = object : WindowAdapter() {
        override fun windowClosing(e: WindowEvent) { if (dismissOnEscape) dismissLater() }
        override fun windowClosed(e: WindowEvent) = close()
        override fun windowLostFocus(e: WindowEvent) {
            if (lifecycle.acceptsEvents && !dialog && focusable && dismissOutside && !belongsTo(e.oppositeWindow, owner)) {
                SwingUtilities.invokeLater {
                    if (lifecycle.acceptsEvents && window.isShowing && !belongsTo(manager.activeWindow, owner)) dismissLater()
                }
            }
        }
    }
    fun handleUnhandledEscape(): Boolean {
        if (!lifecycle.acceptsEvents || !dismissOnEscape) return false
        dismissLater()
        return true
    }

    private fun dismissLater() = lifecycle.requestDismiss(dismiss)

    fun mayTakeFocus(): Boolean =
        lifecycle.acceptsEvents && focusable && window.isShowing && manager.activeWindow === window

    private val outsideMouse = AWTEventListener { event ->
        if (!dismissOutside || !lifecycle.acceptsEvents || !window.isShowing || event !is MouseEvent || event.id != MouseEvent.MOUSE_PRESSED)
            return@AWTEventListener
        val source = event.component ?: return@AWTEventListener
        val eventWindow = (source as? Window) ?: SwingUtilities.getWindowAncestor(source)
        if (belongsTo(eventWindow, owner) && !belongsTo(eventWindow, window)) {
            dismissLater()
        } else if (!dialog && eventWindow === window) {
            val bounds = appliedRegion?.let { (region, viewport) -> peerHitRegion(region, viewport) }
            val local = SwingUtilities.convertPoint(source, event.point, panel)
            if (bounds != null && !bounds.contains(local)) dismissLater()
        }
    }

    fun updateInput(focusable: Boolean, escapeDismisses: Boolean, outsideDismisses: Boolean) {
        if (!lifecycle.acceptsEvents) return
        this.focusable = focusable
        dismissOnEscape = focusable && escapeDismisses
        dismissOutside = outsideDismisses
        window.focusableWindowState = focusable
        window.isAutoRequestFocus = focusable
        panel.isFocusable = focusable
    }

    fun attach() {
        if (focusable) {
            savedOwnerFocus = manager.focusOwner?.takeIf {
                (it as? Window ?: SwingUtilities.getWindowAncestor(it)) === owner
            }
        }
        owner.addComponentListener(ownerBounds)
        if (viewport !== owner) viewport.addComponentListener(ownerBounds)
        viewport.addHierarchyListener(hierarchy)
        owner.addWindowListener(ownerEvents)
        ownerFrame?.addWindowStateListener(ownerEvents)
        window.addWindowListener(childEvents)
        window.addWindowFocusListener(childEvents)
        if (!dialog) Toolkit.getDefaultToolkit().addAWTEventListener(outsideMouse, AWTEvent.MOUSE_EVENT_MASK)
        if (usesVirtualViewport) owner.addPropertyChangeListener("graphicsConfiguration", ownerMonitorChanged)
        alignWithOwner()
        if (java.lang.Boolean.getBoolean("glasmio.windows.ownedPresentation.trace")) {
            System.getLogger("GlasmioOwnedPresentation").log(
                System.Logger.Level.INFO,
                "attached dialog={0}, ownerMatched={1}, transparent={2}, showing={3}, renderer={4}",
                dialog, window.owner === owner, !window.isOpaque, window.isShowing, runCatching { panel.renderApi }.getOrNull(),
            )
        }
    }

    private fun alignWithOwner() {
        if (!lifecycle.acceptsEvents) return
        if (windowsOwnerIconified(ownerFrame?.extendedState ?: Frame.NORMAL) ||
            !viewport.isShowing || viewport.width <= 0 || viewport.height <= 0
        ) {
            window.isVisible = false
            return
        }
        val location = runCatching { viewport.locationOnScreen }.getOrNull() ?: return
        val bounds = Rectangle(location.x, location.y, viewport.width, viewport.height)
        if (dialog) {
            if (window.bounds != bounds) window.bounds = bounds
            if (!window.isVisible) window.isVisible = true
            return
        }

        // Native backing must never exceed the owner client or the monitor's
        // usable area, even during the initial measure or full-size fallback.
        val work = ownedPopupWorkArea(owner, viewport, bounds)
        geometry = work
        if (work == null) {
            window.isVisible = false
            return
        }
        val priorCrop = compactCrop?.value
        if (priorCrop != null && (priorCrop.originalPeer != bounds || !work.work.contains(priorCrop.peer))) {
            if (mayUseCompactSelector && priorCrop.nativeWorkArea != null) {
                dismissLater()
                window.isVisible = false
                return
            }
            compactCrop?.value = null
        }
        if (mayUseCompactSelector && !preflightApplied) {
            preflightApplied = true
            val plan = requireNotNull(preflight)
            compactCrop?.value = compactSelectorPreShowBounds(
                plan, bounds, work.monitor, work.scaleX, work.scaleY, work.work,
            )
        }
        if (fitsAnchor && !mayUseCompactSelector) {
            val region = appliedRegion
            compactCrop?.value = if (region != null && work.matches(region.second))
                compactAnchoredCrop(bounds, region.second, region.first, work.work)
            else null
        }

        val safeCrop = compactCrop?.value ?: compactAnchoredCrop(
            bounds, work.ownerPixels, IntRect(IntOffset.Zero, work.ownerPixels), work.work,
        )?.copy(nativeWorkArea = null)
        if (safeCrop == null) {
            window.isVisible = false
            return
        }
        compactCrop?.value = safeCrop
        if (window.bounds != safeCrop.peer) window.bounds = safeCrop.peer
        appliedRegion?.let { (region, viewport) -> applyHitRegion(region, viewport) }
        if (!window.isVisible) window.isVisible = true
    }

    private fun restoreFullSelectorBounds() {
        if (compactCrop?.value == null) return
        compactCrop.value = null
        alignWithOwner()
    }

    fun confirmMeasuredSelector(source: Rect, target: Rect): Boolean {
        val current = compactCrop?.value?.takeIf { it.nativeWorkArea != null } ?: return true
        val measured = current.measuredSelector(requireNotNull(preflight), source, target)
        if (measured != null && Rectangle(current.peer).apply { grow(2, 2) }.contains(measured.peer)) return true
        if (!compactFallbackPosted) {
            compactFallbackPosted = true
            SwingUtilities.invokeLater {
                compactFallbackPosted = false
                if (lifecycle.acceptsEvents) {
                    if (measured != null && current.nativeWorkArea != null && compactCrop?.value == current) {
                        compactCrop?.value = measured
                        alignWithOwner()
                    } else restoreFullSelectorBounds()
                }
            }
        }
        // Do not open the visible morph with a clipped endpoint. Restoring the
        // full native bounds causes a new authoritative child measure.
        return false
    }

    fun maximizedContentBounds(viewport: IntSize): IntRect? = geometry?.pixels(viewport)

    fun queueHitRegion(region: IntRect, viewport: IntSize) {
        val next = region to viewport
        if (!lifecycle.acceptsEvents || next == (queuedRegion ?: appliedRegion)) return
        queuedRegion = next
        if (regionPosted) return
        regionPosted = true
        SwingUtilities.invokeLater {
            regionPosted = false
            val update = queuedRegion
            queuedRegion = null
            if (lifecycle.acceptsEvents && update != null) {
                appliedRegion = update
                if (fitsAnchor) alignWithOwner() else applyHitRegion(update.first, update.second)
            }
        }
    }

    private fun peerHitRegion(region: IntRect, viewport: IntSize): Rectangle =
        compactCrop?.value?.toPeerHitRegion(region) ?: toAwtRect(region, viewport, window.width, window.height)

    private fun applyHitRegion(region: IntRect, viewport: IntSize) {
        if (transparent || !canSetShape || dialog) return
        val mask = peerHitRegion(region, viewport)
        val next = if (mask.isEmpty) Rectangle(0, 0, 1, 1) else mask
        if (window.shape?.bounds != next) window.shape = next
    }

    fun close() = lifecycle.requestClose(::unbindAndDispose)

    private fun unbindAndDispose() {
        val restore = savedOwnerFocus.takeIf { belongsTo(manager.focusedWindow, window) }
        savedOwnerFocus = null
        owner.removeComponentListener(ownerBounds)
        if (viewport !== owner) viewport.removeComponentListener(ownerBounds)
        viewport.removeHierarchyListener(hierarchy)
        owner.removeWindowListener(ownerEvents)
        ownerFrame?.removeWindowStateListener(ownerEvents)
        window.removeWindowListener(childEvents)
        window.removeWindowFocusListener(childEvents)
        if (!dialog) Toolkit.getDefaultToolkit().removeAWTEventListener(outsideMouse)
        if (usesVirtualViewport) owner.removePropertyChangeListener("graphicsConfiguration", ownerMonitorChanged)
        try {
            window.dispose()
        } finally {
            panel.dispose()
        }
        if (restore != null) {
            SwingUtilities.invokeLater {
                val current = manager.focusOwner
                // Keep focus in a newer popup/window, or with a control the owner already focused.
                if (owner.isShowing && manager.activeWindow === owner &&
                    (current == null || current === owner) && restore.isShowing && restore.isFocusable
                ) restore.requestFocusInWindow()
            }
        }
        if (java.lang.Boolean.getBoolean("glasmio.windows.ownedPresentation.trace")) {
            System.getLogger("GlasmioOwnedPresentation").log(
                System.Logger.Level.INFO, "disposed showing={0}, displayable={1}", window.isShowing, window.isDisplayable,
            )
        }
    }
}

private fun belongsTo(candidate: Window?, root: Window): Boolean =
    generateSequence(candidate) { it.owner }.any { it === root }

/** Compose measures physical pixels; AWT window bounds and shape use logical units. */
internal fun toAwtRect(region: IntRect, viewport: IntSize, width: Int, height: Int): Rectangle {
    if (viewport.width <= 0 || viewport.height <= 0 || width <= 0 || height <= 0) return Rectangle()
    val sx = width.toDouble() / viewport.width
    val sy = height.toDouble() / viewport.height
    val left = floor(region.left * sx).toInt().coerceIn(0, width)
    val top = floor(region.top * sy).toInt().coerceIn(0, height)
    val right = ceil(region.right * sx).toInt().coerceIn(left, width)
    val bottom = ceil(region.bottom * sy).toInt().coerceIn(top, height)
    return Rectangle(left, top, right - left, bottom - top)
}

/** The inputs are AWT logical screen coordinates; the result is local Compose physical pixels. */
internal fun ownedClientWorkPixels(client: Rectangle, workArea: Rectangle, viewport: IntSize): IntRect? {
    if (client.isEmpty || workArea.isEmpty || viewport.width <= 0 || viewport.height <= 0) return null
    val visible = client.intersection(workArea)
    if (visible.isEmpty) return null
    val sx = viewport.width.toDouble() / client.width
    val sy = viewport.height.toDouble() / client.height
    val left = ceil((visible.x - client.x) * sx).toInt().coerceIn(0, viewport.width)
    val top = ceil((visible.y - client.y) * sy).toInt().coerceIn(0, viewport.height)
    val right = floor((visible.x - client.x + visible.width) * sx).toInt().coerceIn(left, viewport.width)
    val bottom = floor((visible.y - client.y + visible.height) * sy).toInt().coerceIn(top, viewport.height)
    return if (right > left && bottom > top) IntRect(left, top, right, bottom) else null
}

internal fun anchoredOwnedPosition(
    requested: IntOffset,
    content: IntSize,
    viewport: IntSize,
    clipsToOwner: Boolean,
    maximizedWorkPixels: IntRect?,
): IntOffset {
    val owner = IntRect(IntOffset.Zero, viewport)
    // A window-wide transition records in the owner's coordinate system.
    val limit = if (content == viewport) {
        if (clipsToOwner) owner else return requested
    } else {
        maximizedWorkPixels ?: if (clipsToOwner) owner else return requested
    }
    return IntOffset(
        requested.x.coerceIn(limit.left, (limit.right - content.width).coerceAtLeast(limit.left)),
        requested.y.coerceIn(limit.top, (limit.bottom - content.height).coerceAtLeast(limit.top)),
    )
}

internal fun windowsOwnerIconified(state: Int): Boolean = (state and Frame.ICONIFIED) != 0
