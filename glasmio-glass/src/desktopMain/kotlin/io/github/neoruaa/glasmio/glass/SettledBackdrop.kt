// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
package io.github.neoruaa.glasmio.glass

import androidx.annotation.RestrictTo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.hasBuiltInLayerBlockIndependentSource

/** Refreshes a modal's capture when its presenting window draws and its geometry is settled. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@Composable
fun rememberSettledBackdrop(
    backdrop: Backdrop,
    sourceView: WindowInfo,
    isSettled: () -> Boolean,
): SettledBackdrop = rememberSettledBackdrop(backdrop, sourceView, isSettled, refreshWhileMoving = false)

/** Menus can keep sampling their presenting window while their own geometry moves. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@Composable
fun rememberSettledBackdrop(
    backdrop: Backdrop,
    sourceView: WindowInfo,
    isSettled: () -> Boolean,
    refreshWhileMoving: Boolean,
    allowRefresh: () -> Boolean = { true },
): SettledBackdrop {
    val source = rememberCrossWindowBackdrop(backdrop)
    val currentGate = rememberUpdatedState(isSettled)
    val currentAllowRefresh = rememberUpdatedState(allowRefresh)
    val settled = remember(source, refreshWhileMoving) {
        SettledBackdrop(source, refreshWhileMoving, { currentGate.value() }) {
            currentAllowRefresh.value()
        }
    }
    val consumerView = LocalWindowInfo.current
    DisposableEffect(settled, sourceView, consumerView) {
        onDispose(settled.observe(sourceView, consumerView))
    }
    LaunchedEffect(settled) {
        snapshotFlow { settled.canRefresh }.collect { if (it) settled.refresh() }
    }
    return settled
}

@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
class SettledBackdrop internal constructor(
    private val source: Backdrop,
    internal val refreshWhileMoving: Boolean,
    private val settled: () -> Boolean,
    private val allowRefresh: () -> Boolean,
) : ViewportBackdrop {
    private val version = mutableIntStateOf(0)
    private val observers = LinkedHashSet<() -> Unit>()
    private var observerSnapshot = emptyList<() -> Unit>()

    val isSettled: Boolean get() = settled()
    internal val canRefresh: Boolean get() = allowRefresh() && (refreshWhileMoving || isSettled)
    val revision: Int get() = version.intValue
    override val isCoordinatesDependent: Boolean get() = source.isCoordinatesDependent
    internal fun morphEndpointSignature(root: LayoutCoordinates, density: Density, viewport: Rect): Any? {
        // Preserve the original draw/refresh side effects for freezing or externally gated captures.
        if (!refreshWhileMoving || !canRefresh) return null
        return source.morphEndpointSignature(root, density, viewport)?.let { revision to it }
    }

    internal fun hasLayerBlockIndependentSource(): Boolean = source.hasBuiltInLayerBlockIndependentSource()

    override fun observeSourceChanges(observer: () -> Unit): () -> Unit {
        if (observers.add(observer)) observerSnapshot = observers.toList()
        return { if (observers.remove(observer)) observerSnapshot = observers.toList() }
    }

    internal fun refresh() {
        if (!canRefresh) return
        version.intValue++
        observerSnapshot.forEach { it() }
    }

    internal fun observe(sourceView: WindowInfo, consumerView: WindowInfo): () -> Unit {
        // Subscribe to the presenting layer, never the whole consumer window (feedback loop).
        // Graphic-layer re-recordings are the invalidation signals available on Skia.
        return source.observeSourceChanges {
            Snapshot.withoutReadObservation { refresh() }
        }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        when (val backdrop = source) {
            is CrossWindowBackdrop -> with(backdrop) { drawSource(density, coordinates, allowRefresh()) }
            else -> with(backdrop) { drawBackdrop(density, coordinates, layerBlock) }
        }
    }

    override fun DrawScope.drawViewport(density: Density, coordinates: LayoutCoordinates, viewport: Rect) {
        val backdrop = source
        if (backdrop is ViewportBackdrop) with(backdrop) { drawViewport(density, coordinates, viewport) }
        else drawBackdrop(density, coordinates, null)
    }
}
