// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop

/** An app-owned lower source visible to optical consumers only, not a window fill. */
val LocalGlasmioPrivateWindowOptics = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun GlasmioPrivateWindowOptics(
    sampleOnly: (DrawScope.() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val drawSample = rememberUpdatedState(sampleOnly)
    val source = rememberLayerBackdrop(onDraw = remember { { drawSample.value?.invoke(this) } })
    val available = sampleOnly != null
    Box(Modifier.fillMaxSize()) {
        if (available) {
            // Empty visible output. Capture is separate from the hosted content
            // and can attach/detach without disposing the navigation subtree.
            Box(Modifier.matchParentSize().layerBackdrop(source, reuseContent = false).trackBackdropPosition(source))
        }
        CompositionLocalProvider(LocalGlasmioPrivateWindowOptics provides source.takeIf { available }) { content() }
    }
}

/** Sample the optical underlay before the app: opaque authored app pixels remain authoritative. */
@Composable
fun rememberPrivateWindowOpticsBehind(app: Backdrop): Backdrop {
    val lower = LocalGlasmioPrivateWindowOptics.current ?: return app
    if (app === lower || app is PrivateWindowOpticsBackdrop && app.lower === lower) return app
    return remember(app, lower) { PrivateWindowOpticsBackdrop(lower, app) }
}

internal class PrivateWindowOpticsBackdrop(val lower: Backdrop, val app: Backdrop) : Backdrop {
    internal val scopeTransform = Matrix()
    override val isCoordinatesDependent: Boolean = lower.isCoordinatesDependent || app.isCoordinatesDependent

    override fun observeSourceChanges(observer: () -> Unit): () -> Unit {
        val releaseLower = lower.observeSourceChanges(observer)
        val releaseApp = app.observeSourceChanges(observer)
        return { releaseLower(); releaseApp() }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        with(lower) { drawBackdrop(density, coordinates, layerBlock) }
        with(app) { drawBackdrop(density, coordinates, layerBlock) }
    }
}
