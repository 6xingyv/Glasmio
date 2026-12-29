/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render.internal

import android.os.Trace
import android.os.Build
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize

internal inline fun <T> traceGlasmioRender(label: () -> String, block: () -> T): T {
    if (!Trace.isEnabled()) return block()
    Trace.beginSection(label())
    return try {
        block()
    } finally {
        Trace.endSection()
    }
}
internal const val FilterOutputInset = 4

// Android RenderNode already uses the recorded layer bounds by default.
internal fun GraphicsLayer.setCappedBackdropClip(extent: IntSize?) {
    clip = extent != null
}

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

internal fun DrawScope.retainsHardwareBackdropChild(): Boolean =
    Build.VERSION.SDK_INT >= 29 && drawContext.canvas.nativeCanvas.isHardwareAccelerated
