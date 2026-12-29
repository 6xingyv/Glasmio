/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.awt.Component
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.beans.PropertyChangeListener
import javax.swing.RootPaneContainer
import kotlin.math.roundToInt

internal data class OwnedPopupWorkArea(
    val client: Rectangle,
    val monitor: Rectangle,
    val work: Rectangle,
    val scaleX: Double,
    val scaleY: Double,
) {
    // Keep the logical origin at the client origin even when the native clip
    // is smaller because part of the owner is outside the monitor work area.
    fun pixels(viewport: IntSize): IntRect? =
        if (matches(viewport)) ownedClientWorkPixels(client, work, viewport) else null

    fun matches(viewport: IntSize): Boolean =
        !client.isEmpty && viewport.width > 0 && viewport.height > 0 &&
            kotlin.math.abs(viewport.width - client.width * scaleX) <= 2 &&
            kotlin.math.abs(viewport.height - client.height * scaleY) <= 2

    val ownerPixels get() = IntSize(
        (client.width * scaleX).roundToInt().coerceAtLeast(1),
        (client.height * scaleY).roundToInt().coerceAtLeast(1),
    )
}

internal fun ownedPopupWorkArea(owner: Window, viewport: Component, knownClient: Rectangle? = null): OwnedPopupWorkArea? {
    if (!viewport.isShowing) return null
    val config = owner.graphicsConfiguration ?: return null
    val transform = config.defaultTransform
    if (!transform.scaleX.isFinite() || !transform.scaleY.isFinite() ||
        transform.scaleX <= 0 || transform.scaleY <= 0 || transform.shearX != 0.0 || transform.shearY != 0.0
    ) return null
    val screen = config.bounds
    val insets = runCatching { Toolkit.getDefaultToolkit().getScreenInsets(config) }.getOrNull() ?: return null
    val work = Rectangle(screen.x + insets.left, screen.y + insets.top,
        screen.width - insets.left - insets.right, screen.height - insets.top - insets.bottom)
    if (work.isEmpty) return null
    val client = knownClient ?: run {
        val origin = runCatching { viewport.locationOnScreen }.getOrNull() ?: return null
        Rectangle(origin.x, origin.y, viewport.width, viewport.height)
    }
    if (client.isEmpty || !screen.intersects(client)) return null
    val visibleClient = client.intersection(work)
    if (visibleClient.isEmpty) return null
    return OwnedPopupWorkArea(client, screen, visibleClient, transform.scaleX, transform.scaleY)
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun rememberOwnedPopupWorkArea(density: Density, enabled: Boolean = true): OwnedPopupWorkArea? {
    if (!enabled || !System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true) ||
        (!usesInWindowPopup() && System.getProperty("glasmio.windows.ownedPresentation", "true").equals("false", true))
    ) return null
    val owner = LocalAwtWindow.current ?: return null
    val viewport = (owner as? RootPaneContainer)?.contentPane ?: owner
    fun read(): OwnedPopupWorkArea? = ownedPopupWorkArea(owner, viewport)?.takeIf {
        kotlin.math.abs(it.scaleX - density.density) <= .01 &&
            kotlin.math.abs(it.scaleY - density.density) <= .01
    }
    var value by remember(owner, viewport, density) { mutableStateOf(read()) }
    DisposableEffect(owner, viewport, density) {
        val changes = object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent) { value = read() }
            override fun componentResized(e: ComponentEvent) { value = read() }
            override fun componentShown(e: ComponentEvent) { value = read() }
            override fun componentHidden(e: ComponentEvent) { value = null }
        }
        val configuration = PropertyChangeListener { value = read() }
        owner.addComponentListener(changes)
        if (owner !== viewport) viewport.addComponentListener(changes)
        owner.addPropertyChangeListener("graphicsConfiguration", configuration)
        value = read()
        onDispose {
            owner.removeComponentListener(changes)
            if (owner !== viewport) viewport.removeComponentListener(changes)
            owner.removePropertyChangeListener("graphicsConfiguration", configuration)
        }
    }
    return value
}

