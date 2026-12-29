/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.awt.Rectangle
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Everything needed before the child has a native surface. All screen values are Compose pixels. */
internal data class CompactSelectorPreflight(
    val viewport: IntSize,
    val screenOrigin: Offset,
    val source: Rect,
    val predictedDestination: Rect,
    val marginPx: Float,
    val density: Float,
    val useScreenWorkArea: Boolean = false,
)

/** A real smaller peer, but child positioning remains in the original owner client pixels. */
internal data class OwnedSelectorCrop(
    val originalPeer: Rectangle,
    val peer: Rectangle,
    val viewport: IntSize,
    val origin: IntOffset,
    val nativeWorkArea: Rectangle? = null,
)

internal fun candidateSelectorCrop(
    full: Rectangle,
    viewport: IntSize,
    windowScreenOrigin: Offset,
    source: Rect,
    destination: Rect,
    shadowAndMotionMargin: Float,
    screenWorkArea: Rectangle? = null,
): OwnedSelectorCrop? {
    if (full.isEmpty || viewport.width <= 0 || viewport.height <= 0 || !shadowAndMotionMargin.isFinite() ||
        shadowAndMotionMargin <= 0f || source.isEmpty || destination.isEmpty) return null
    val values = listOf(windowScreenOrigin.x, windowScreenOrigin.y, source.left, source.top, source.right,
        source.bottom, destination.left, destination.top, destination.right, destination.bottom)
    if (values.any { !it.isFinite() }) return null
    val local = IntRect(
        floor(minOf(source.left, destination.left) - windowScreenOrigin.x - shadowAndMotionMargin).toInt(),
        floor(minOf(source.top, destination.top) - windowScreenOrigin.y - shadowAndMotionMargin).toInt(),
        ceil(maxOf(source.right, destination.right) - windowScreenOrigin.x + shadowAndMotionMargin).toInt(),
        ceil(maxOf(source.bottom, destination.bottom) - windowScreenOrigin.y + shadowAndMotionMargin).toInt(),
    )
    if (screenWorkArea != null) {
        val crop = compactAnchoredCrop(full, viewport, local, screenWorkArea) ?: return null
        // A popup must stay a bounded peer, not turn into a captured-monitor-sized window.
        if (crop.peer.width.toLong() * crop.peer.height >= .80 * screenWorkArea.width * screenWorkArea.height)
            return null
        return crop
    }
    val awt = toAwtRect(local, viewport, full.width, full.height)
    // Preserve the original narrowly scoped optimization when screen geometry is untrusted.
    if (awt.isEmpty || awt.width.toLong() * awt.height >= 0.70 * full.width * full.height) return null
    return ownerCrop(full, viewport, Rectangle(full.x + awt.x, full.y + awt.y, awt.width, awt.height), null)
}

internal fun compactSelectorPreShowBounds(
    plan: CompactSelectorPreflight,
    ownerClient: Rectangle,
    monitorBounds: Rectangle,
    scaleX: Double,
    scaleY: Double,
    screenWorkArea: Rectangle? = null,
): OwnedSelectorCrop? {
    if (!plan.density.isFinite() || plan.density <= 0 ||
        !(if (screenWorkArea != null) monitorBounds.intersects(ownerClient) else monitorBounds.contains(ownerClient)) ||
        kotlin.math.abs(scaleX - plan.density) > .01 || kotlin.math.abs(scaleY - plan.density) > .01 ||
        kotlin.math.abs(plan.viewport.width - ownerClient.width * scaleX) > 2 ||
        kotlin.math.abs(plan.viewport.height - ownerClient.height * scaleY) > 2
    ) return null
    return candidateSelectorCrop(ownerClient, plan.viewport, plan.screenOrigin, plan.source,
        plan.predictedDestination, plan.marginPx, screenWorkArea)
}

internal fun OwnedSelectorCrop.measuredSelector(plan: CompactSelectorPreflight, source: Rect, target: Rect): OwnedSelectorCrop? =
    candidateSelectorCrop(originalPeer, viewport, plan.screenOrigin, source, target, plan.marginPx, nativeWorkArea)

internal fun compactAnchoredCrop(owner: Rectangle, viewport: IntSize, region: IntRect, work: Rectangle): OwnedSelectorCrop? {
    if (owner.isEmpty || work.isEmpty || viewport.width <= 0 || viewport.height <= 0 || region.isEmpty) return null
    val sx = owner.width.toDouble() / viewport.width
    val sy = owner.height.toDouble() / viewport.height
    val x = floor(region.left * sx).toInt() + owner.x
    val y = floor(region.top * sy).toInt() + owner.y
    val peer = Rectangle(x, y, ceil(region.right * sx).toInt() + owner.x - x,
        ceil(region.bottom * sy).toInt() + owner.y - y).intersection(work).intersection(owner)
    if (peer.isEmpty) return null
    return ownerCrop(owner, viewport, peer, work)
}

private fun ownerCrop(owner: Rectangle, viewport: IntSize, peer: Rectangle, nativeWorkArea: Rectangle?): OwnedSelectorCrop {
    val origin = IntOffset(
        ((peer.x - owner.x).toDouble() * viewport.width / owner.width).roundToInt(),
        ((peer.y - owner.y).toDouble() * viewport.height / owner.height).roundToInt(),
    )
    return OwnedSelectorCrop(owner, peer, viewport, origin, nativeWorkArea)
}


internal fun OwnedSelectorCrop.toPeerHitRegion(region: IntRect): Rectangle {
    val local = region.translate(IntOffset(-origin.x, -origin.y))
    val visiblePx = IntSize(
        (peer.width.toDouble() * viewport.width / originalPeer.width).roundToInt().coerceAtLeast(1),
        (peer.height.toDouble() * viewport.height / originalPeer.height).roundToInt().coerceAtLeast(1),
    )
    return toAwtRect(local, visiblePx, peer.width, peer.height)
}
