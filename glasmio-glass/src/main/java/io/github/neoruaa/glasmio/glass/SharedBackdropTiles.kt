package io.github.neoruaa.glasmio.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.glass.render.internal.retainsHardwareBackdropChild
import kotlin.math.ceil
import kotlin.math.floor

/** The region is in the *original* half-resolution band, not in consumer coordinates. */
internal data class SharedBackdropTileKey(
    val sourceSize: IntSize,
    val bandTop: Int,
    val bandRows: Int,
    val texels: IntRect,
) {
    val logicalLeft get() = texels.left * 2f
    val logicalTop get() = bandTop + texels.top * 2f
}

internal fun sharedBackdropTile(
    sourceSize: IntSize,
    bandTop: Int,
    bandRows: Int,
    window: Rect,
): SharedBackdropTileKey? {
    if (!window.isFinite || window.isEmpty || sourceSize.width !in 1..16384 ||
        bandRows !in 1..16384 || bandTop < 0 || bandRows + bandTop > sourceSize.height
    ) return null
    val width = (sourceSize.width + 1) / 2
    val height = (bandRows + 1) / 2
    // Keep two original texels beyond the complete consumer input for interpolation.
    // Round the window out, never shift the original half-rate sampling lattice.
    fun first(value: Float, limit: Int): Int {
        val n = floor(value * .5f - 2f).toInt().coerceIn(0, limit)
        return n / 64 * 64
    }
    fun last(value: Float, limit: Int): Int {
        val n = ceil(value * .5f + 2f).toInt().coerceIn(0, limit)
        return ((n + 63) / 64 * 64).coerceAtMost(limit)
    }
    val rect = IntRect(
        first(window.left, width), first(window.top - bandTop, height),
        last(window.right, width), last(window.bottom - bandTop, height),
    )
    // Small and shared across lenses. Never allocate another predominantly full band.
    val area = rect.width.toLong() * rect.height
    if (area <= 0 || area > 192_000L || area * 4 >= width.toLong() * height * 3) return null
    return SharedBackdropTileKey(sourceSize, bandTop, bandRows, rect)
}

internal class SharedBackdropTiles(layers: List<GraphicsLayer>) {
    private class Slot(val layer: GraphicsLayer) {
        var key: SharedBackdropTileKey? = null
        var revision = -1L
        var liveChild = false
    }
    private val slots = layers.map(::Slot)

    fun acquire(
        scope: DrawScope,
        source: LayerBackdrop,
        key: SharedBackdropTileKey,
        prepareClip: (GraphicsLayer, IntSize) -> Unit,
    ): GraphicsLayer? {
        // A retained downstream display list can still point at a slot. Never
        // reassign one to a different region. Exhaustion falls back to the band.
        val slot = slots.firstOrNull { it.key == key } ?: slots.firstOrNull { it.key == null } ?: return null
        val liveChild = scope.retainsHardwareBackdropChild()
        if (slot.key != key || slot.liveChild != liveChild || (!liveChild && slot.revision != source.recordingRevision)) {
            val size = IntSize(key.texels.width, key.texels.height)
            slot.layer.clip = true
            slot.layer.compositingStrategy = CompositingStrategy.Offscreen
            prepareClip(slot.layer, size)
            slot.layer.record(scope, scope.layoutDirection, size) {
                withTransform({
                    scale(.5f, .5f, Offset.Zero)
                    translate(-key.logicalLeft, -key.logicalTop)
                }) { drawLayer(source.graphicsLayer) }
            }
            slot.key = key
            slot.liveChild = liveChild
            slot.revision = source.recordingRevision
        }
        return slot.layer
    }
}
