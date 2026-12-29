/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render.backdrops

import androidx.annotation.RestrictTo
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import io.github.neoruaa.glasmio.glass.render.internal.recordLayer
import io.github.neoruaa.glasmio.glass.render.internal.retainsHardwareBackdropChild
import io.github.neoruaa.glasmio.glass.render.internal.setCappedBackdropClip
import java.util.IdentityHashMap
import kotlin.math.ceil

// A later sibling may record the same public layer again before HWUI replays it.
// Keep direct visible drawing for all attached owners of a shared capture layer.
private val CaptureOwners = IdentityHashMap<GraphicsLayer, MutableSet<LayerBackdropNode>>()

fun Modifier.layerBackdrop(backdrop: LayerBackdrop): Modifier =
    layerBackdrop(backdrop, reuseContent = false, maxCaptureHeight = Dp.Unspecified)

/**
 * [reuseContent] records once and replays the captured content on screen. Opt in only when
 * content draws identically in the visible and capture scopes, including graphicsLayer reads.
 */
fun Modifier.layerBackdrop(backdrop: LayerBackdrop, reuseContent: Boolean): Modifier =
    layerBackdrop(backdrop, reuseContent = reuseContent, maxCaptureHeight = Dp.Unspecified)

internal fun Modifier.layerBackdrop(
    backdrop: LayerBackdrop,
    reuseContent: Boolean,
    maxCaptureHeight: Dp,
): Modifier = this then LayerBackdropElement(backdrop, reuseContent, captureEnabled = true, maxCaptureHeight = maxCaptureHeight)

/** Keep source coordinates attached while its owner has no visible or external consumer. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
fun Modifier.conditionalLayerBackdrop(
    backdrop: LayerBackdrop,
    captureEnabled: Boolean,
    maxCaptureHeight: Dp = Dp.Unspecified,
    reuseContent: Boolean = false,
): Modifier = this then LayerBackdropElement(
    backdrop,
    reuseContent = reuseContent,
    captureEnabled = captureEnabled,
    maxCaptureHeight = maxCaptureHeight,
)

// Only the library-owned sampledColor overload supplies this invariant. An arbitrary
// composable can have child layers or draw-state effects and must never use it.
internal fun Modifier.recordOwnedUniformBackdrop(backdrop: LayerBackdrop, color: Color): Modifier =
    this then LayerBackdropElement(backdrop, true, true, Dp.Unspecified, color)

private class LayerBackdropElement(
    val backdrop: LayerBackdrop,
    val reuseContent: Boolean,
    val captureEnabled: Boolean,
    val maxCaptureHeight: Dp,
    val uniformColor: Color = Color.Unspecified,
) : ModifierNodeElement<LayerBackdropNode>() {

    override fun create(): LayerBackdropNode {
        return LayerBackdropNode(backdrop, reuseContent, captureEnabled, maxCaptureHeight, uniformColor)
    }

    override fun update(node: LayerBackdropNode) {
        node.updateBackdrop(backdrop)
        node.reuseContent = reuseContent
        node.captureEnabled = captureEnabled
        node.maxCaptureHeight = maxCaptureHeight
        node.uniformColor = uniformColor
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "layerBackdrop"
        properties["backdrop"] = backdrop
        properties["reuseContent"] = reuseContent
        properties["captureEnabled"] = captureEnabled
        properties["maxCaptureHeight"] = maxCaptureHeight
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerBackdropElement) return false

        if (backdrop != other.backdrop) return false
        if (reuseContent != other.reuseContent || captureEnabled != other.captureEnabled ||
            maxCaptureHeight != other.maxCaptureHeight || uniformColor != other.uniformColor
        ) return false

        return true
    }

    override fun hashCode(): Int {
        var result = 31 * backdrop.hashCode() + reuseContent.hashCode()
        result = 31 * result + captureEnabled.hashCode()
        result = 31 * result + maxCaptureHeight.hashCode()
        return 31 * result + uniformColor.hashCode()
    }
}

private class LayerBackdropNode(
    var backdrop: LayerBackdrop,
    var reuseContent: Boolean,
    var captureEnabled: Boolean,
    var maxCaptureHeight: Dp,
    var uniformColor: Color,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    private var registeredLayer: GraphicsLayer? = null
    private var contentLayer: GraphicsLayer? = null
    private var clipsCapture = false
    private var liveCappedReplaySize = IntSize.Zero
    private var recordedUniformColor = Color.Unspecified
    private var recordedUniformSize = IntSize.Zero

    fun updateBackdrop(value: LayerBackdrop) {
        if (backdrop === value) return
        unregisterCapture()
        backdrop.clearRecordingCoordinates()
        backdrop = value
        if (isAttached) registerCapture()
    }

    private fun registerCapture() {
        val layer = backdrop.graphicsLayer
        registeredLayer = layer
        val owners = CaptureOwners.getOrPut(layer) { LinkedHashSet() }
        owners.add(this)
        owners.forEach { it.invalidateDraw() }
    }

    private fun unregisterCapture() {
        liveCappedReplaySize = IntSize.Zero
        recordedUniformColor = Color.Unspecified
        val layer = registeredLayer ?: return
        if (clipsCapture) {
            layer.setCappedBackdropClip(null)
            clipsCapture = false
        }
        registeredLayer = null
        val owners = CaptureOwners[layer] ?: return
        owners.remove(this)
        if (owners.isEmpty()) CaptureOwners.remove(layer)
        else owners.forEach { it.invalidateDraw() }
    }

    override fun onAttach() {
        registerCapture()
    }

    override fun ContentDrawScope.draw() {
        if (!captureEnabled) {
            liveCappedReplaySize = IntSize.Zero
            recordedUniformColor = Color.Unspecified
            drawContent()
            return
        }
        val layer = backdrop.graphicsLayer
        val capsHeight = maxCaptureHeight.value.isFinite()
        if (!capsHeight) liveCappedReplaySize = IntSize.Zero
        if (!capsHeight && clipsCapture) {
            layer.setCappedBackdropClip(null)
            clipsCapture = false
        }
        val canReuseVisible = !capsHeight && reuseContent && backdrop.recordsContent &&
            CaptureOwners[layer]?.size == 1 && layer.preservesContent()
        val previousUniformColor = recordedUniformColor
        recordedUniformColor = Color.Unspecified
        val fullSize = if (uniformColor != Color.Unspecified) size.toIntSize() else IntSize.Zero
        if (canReuseVisible && uniformColor != Color.Unspecified && uniformColor == previousUniformColor &&
            recordedUniformSize == fullSize && layer.size == fullSize
        ) {
            // Nothing in visible overlayContent affects this plane. Do not publish an
            // epoch (or dirty downstream filters) for an unchanged solid recording.
            drawLayer(layer)
            recordedUniformColor = uniformColor
            return
        }
        if (capsHeight) {
            val full = size.toIntSize()
            val canReuse = reuseContent && backdrop.recordsContent && CaptureOwners[layer]?.size == 1
            if (canReuse && full.width > 0 && full.height > 0) {
                // Record the full page display list once, replay on screen, and feed the capped
                // scroll-edge blur backdrop from the same live display list without executing
                // every child DrawModifierNode twice per frame.
                val cached = contentLayer ?: requireGraphicsContext().createGraphicsLayer().also { contentLayer = it }
                recordLayer(this@LayerBackdropNode, cached) { backdrop.onDraw(this@draw) }
                drawLayer(cached)
                val maxHeightPx = ceil(maxCaptureHeight.toPx()).toInt().coerceAtLeast(1)
                val captureSize = IntSize(full.width, minOf(full.height, maxHeightPx))
                layer.setCappedBackdropClip(captureSize)
                clipsCapture = true
                // HWUI records a child RenderNode reference rather than copying its display
                // list. The parent clip and child identity are unchanged during scrolling.
                // Android software drawing must still capture its own current content.
                val retainsChild = backdrop.ownsViewportReplay && retainsHardwareBackdropChild()
                if (!retainsChild || liveCappedReplaySize != captureSize) {
                    recordLayer(this@LayerBackdropNode, layer, captureSize) {
                        clipRect(0f, 0f, captureSize.width.toFloat(), captureSize.height.toFloat()) {
                            drawLayer(cached)
                        }
                    }
                }
                liveCappedReplaySize = if (retainsChild) captureSize else IntSize.Zero
            } else {
                liveCappedReplaySize = IntSize.Zero
                drawContent()
                if (full.width > 0 && full.height > 0) {
                    val maxHeightPx = ceil(maxCaptureHeight.toPx()).toInt().coerceAtLeast(1)
                    val captureSize = IntSize(full.width, minOf(full.height, maxHeightPx))
                    layer.setCappedBackdropClip(captureSize)
                    clipsCapture = true
                    recordLayer(this@LayerBackdropNode, layer, captureSize) {
                        clipRect(0f, 0f, captureSize.width.toFloat(), captureSize.height.toFloat()) {
                            backdrop.onDraw(this@draw)
                        }
                    }
                }
            }
        } else if (canReuseVisible) {
            // Record once, then replay the same live display list on screen. Calling
            // drawContent before recording repeats all nested backdrop/effect recording.
            recordLayer(this@LayerBackdropNode, layer) { backdrop.onDraw(this@draw) }
            // Drawing callbacks can mutate this public layer during recording. Such a
            // capture must still leave the visible content independent of its properties.
            if (CaptureOwners[layer]?.size == 1 && layer.preservesContent()) {
                drawLayer(layer)
                recordedUniformColor = uniformColor
                recordedUniformSize = fullSize
            } else drawContent()
        } else {
            // Custom captures and externally transformed layers are independent of the
            // visible content. Preserve their original direct-draw/capture behavior.
            layer.clip = false
            drawContent()
            recordLayer(this@LayerBackdropNode, layer) { backdrop.onDraw(this@draw) }
        }
        backdrop.notifySourceRecorded()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            backdrop.layerCoordinates = coordinates
            backdrop.notifySourcePositionChanged()
        }
    }

    override fun onDetach() {
        val graphics = requireGraphicsContext()
        contentLayer?.let {
            graphics.releaseGraphicsLayer(it)
            contentLayer = null
        }
        backdrop.releaseSharedMipCache(graphics)
        unregisterCapture()
        backdrop.clearRecordingCoordinates()
    }
}

/** A plain display-list boundary neither isolates blending nor clips overflow. */
internal fun GraphicsLayer.preservesContent(): Boolean =
    compositingStrategy == CompositingStrategy.Auto && !clip &&
        renderEffect == null && colorFilter == null && blendMode == BlendMode.SrcOver &&
        alpha == 1f && shadowElevation == 0f && topLeft == IntOffset.Zero &&
        scaleX == 1f && scaleY == 1f && translationX == 0f && translationY == 0f &&
        rotationX == 0f && rotationY == 0f && rotationZ == 0f
