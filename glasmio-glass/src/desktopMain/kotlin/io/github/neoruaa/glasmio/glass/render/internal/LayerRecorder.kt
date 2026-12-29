// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render.internal

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.skiaImageFilter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.skia.ImageFilter
import java.util.WeakHashMap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize

internal inline fun <T> traceGlasmioRender(label: () -> String, block: () -> T): T {
    if (!logger.isLoggable(java.util.logging.Level.FINEST)) return block()
    val start = System.nanoTime()
    return try { block() } finally { logger.finest("${label()} ${System.nanoTime() - start} ns") }
}

internal val logger: java.util.logging.Logger = java.util.logging.Logger.getLogger("Glasmio.Skia")

internal const val FilterOutputInset = 4

internal fun DrawScope.recordLayer(
    node: DelegatableNode,
    layer: GraphicsLayer,
    size: IntSize = this.size.toIntSize(),
    block: DrawScope.() -> Unit
) {
    val density = node.requireDensity()
    traceGlasmioRender({ "Glasmio.Layer.record ${size.width}x${size.height} #${System.identityHashCode(layer)}" }) {
        layer.record(size) {
            val prevDensity = drawContext.density
            drawContext.density = density
            try {
                this.block()
            } finally {
                drawContext.density = prevDensity
            }
        }
    }
}

/** HWUI records hardware layer snapshots in 64-pixel backing tiles. */
internal fun IntSize.withFullHardwareBacking(inset: Int = 0): IntSize {
    fun align(value: Int): Int = if (value in 1..Int.MAX_VALUE - 63 - inset * 2) (value + inset * 2 + 63) and -64 else value
    return IntSize(align(width), align(height))
}

/**
 * Compose Desktop RenderNode needs a concrete outline before its first clipped
 * recording and on resize. Keep this local to library-owned rectangular layers;
 * never overwrite the outline of a public LayerBackdrop.
 */
internal fun GraphicsLayer.setGlassBounds(extent: IntSize) {
    if (clip) setRectOutline(size = Size(extent.width.toFloat(), extent.height.toFloat()))
}

internal fun GraphicsLayer.setCappedBackdropClip(extent: IntSize?) {
    if (extent == null) {
        clip = false
        setRectOutline()
    } else {
        // Give the desktop layer its new physical outline before recording a clipped strip.
        setRectOutline(size = Size(extent.width.toFloat(), extent.height.toFloat()))
        clip = true
    }
}

/**
 * Skia evaluates image filters lazily against the destination clip. Packed
 * mipmaps and auxiliary planes live outside that clip. Request one *entire*
 * filtered tile to preserve those samples and the live RenderNode dependency.
 * The 1px skirt prevents identity-crop folding; consumers clip to the real tile.
 * Cache per owner, not globally: resizing replaces the old filter, and recycling
 * an input never feeds its existing wrapper back into itself.
 */
internal class DesktopGlassLayers {
    private class Tile(val extent: IntSize, val source: RenderEffect, val bounded: RenderEffect)
    private val tiles = WeakHashMap<GraphicsLayer, Tile>()

    fun bind(layer: GraphicsLayer, size: IntSize) {
        layer.setGlassBounds(size)
        val current = layer.renderEffect ?: return
        if (size.width <= 0 || size.height <= 0) return
        val old = tiles[layer]
        val source = if (old != null && current === old.bounded) old.source else current
        if (old != null && old.source === source && old.extent == size) {
            if (current !== old.bounded) layer.renderEffect = old.bounded
            return
        }
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        val bounded = ImageFilter.makeTile(
            0f, 0f, w, h, -1f, -1f, w + 1f, h + 1f, source.skiaImageFilter,
        ).asComposeRenderEffect()
        tiles[layer] = Tile(size, source, bounded)
        layer.renderEffect = bounded
    }

    fun record(
        layer: GraphicsLayer,
        density: Density,
        layoutDirection: LayoutDirection,
        size: IntSize,
        block: DrawScope.() -> Unit,
    ) {
        bind(layer, size)
        layer.record(density, layoutDirection, size, block)
    }

    fun clear() = tiles.clear()
}

internal fun DrawScope.retainsHardwareBackdropChild(): Boolean = false
