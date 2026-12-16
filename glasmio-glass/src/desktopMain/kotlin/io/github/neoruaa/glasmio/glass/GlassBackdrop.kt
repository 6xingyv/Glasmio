// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
package io.github.neoruaa.glasmio.glass

import io.github.neoruaa.glasmio.glass.render.internal.setGlassBounds

import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.icons.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.render.Backdrop
import kotlinx.coroutines.CoroutineScope
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.hasBuiltInLayerBlockIndependentSource
import io.github.neoruaa.glasmio.glass.render.backdrops.isLocalColorFill
import io.github.neoruaa.glasmio.glass.render.backdrops.isUnitTranslation
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberBoundedLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.recordingSignature
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.internal.traceGlasmioRender
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.ceil

val LocalGlassBackdrop = compositionLocalOf<Backdrop> {
    error("Glass controls must be hosted by GlasmioBackdropHost or GlasmioBackdropProvider")
}

/** The painted container behind a control lens, separate from its window's glass source. */
@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
val LocalControlLensBackdrop = compositionLocalOf<Backdrop?> { null }

@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
val LocalControlLensHostBackdrop = compositionLocalOf<Backdrop?> { null }

@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
interface ControlLensPaintedBackground : Backdrop {
    val container: Backdrop?
}

@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
val ModifierLocalControlLensBackground = modifierLocalOf<ControlLensPaintedBackground?> { null }

/** Records a surface without its children only when a descendant lens needs it. */
@androidx.annotation.RestrictTo(androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP)
class ControlLensSurfaceSource internal constructor(
    private val parent: Backdrop?,
    private val fill: Color,
) : Backdrop {
    private var users by mutableIntStateOf(0)
    internal val inUse: Boolean get() = users > 0
    internal var recording by mutableStateOf<LayerBackdrop?>(null)
    internal var paintedParent by mutableStateOf<ControlLensPaintedBackground?>(null)

    fun acquire() {
        if (users++ == 0) (parent as? ControlLensSurfaceSource)?.acquire()
    }

    fun release() {
        if (--users == 0) (parent as? ControlLensSurfaceSource)?.release()
    }

    override val isCoordinatesDependent: Boolean get() = true

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val background = paintedParent ?: parent
        if (background == null) drawRect(fill) else with(background) { drawBackdrop(density, coordinates, layerBlock) }
        recording?.let { with(it) { drawBackdrop(density, coordinates, layerBlock) } }
    }
}

/** Backdrop source reserved for modal surfaces that sample the rendered page. */
val LocalBlurBackdrop = staticCompositionLocalOf<Backdrop> {
    error("Blur glass must be hosted by the app backdrop provider")
}

@Composable
fun GlasmioBackdropProvider(
    backdrop: Backdrop,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalGlassBackdrop provides backdrop,
        LocalControlLensHostBackdrop provides backdrop,
        LocalBlurBackdrop provides backdrop,
        content = content,
    )
}

/**
 * Keeps sampled content and glass overlays in separate layers. Glass controls must never be
 * placed inside [sampledContent], otherwise the backdrop can recursively sample itself.
 */
@Composable
fun GlasmioBackdropHost(
    modifier: Modifier = Modifier,
    sampledContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) = BackdropHost(modifier, uniformFill = false, bounded = false, sampledContent, overlayContent)

/** When requested, each material samples within the source bounds, including after later layer changes. */
@Composable
fun GlasmioBackdropHost(
    sampledContentClipped: Boolean,
    modifier: Modifier = Modifier,
    sampledContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) = BackdropHost(modifier, uniformFill = false, bounded = sampledContentClipped, sampledContent, overlayContent)

/**
 * A [GlasmioBackdropHost] whose sampled content is [sampledColor] filling the host.
 *
 * The host declares the fill itself, so glass that moves while sampling only this color, such as
 * a control in scrolled content, keeps its rendered result instead of repeating every pass.
 * Glass is rendered again as usual when an edge of the fill moves within its samples.
 */
@Composable
fun GlasmioBackdropHost(
    sampledColor: Color,
    modifier: Modifier = Modifier,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) = BackdropHost(modifier, uniformFill = true, bounded = false, { Box(Modifier.fillMaxSize().background(sampledColor)) }, overlayContent)

@Composable
private fun BackdropHost(
    modifier: Modifier,
    uniformFill: Boolean,
    bounded: Boolean,
    sampledContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) {
    val backdrop = if (bounded) rememberBoundedLayerBackdrop() else rememberLayerBackdrop()
    // The fill draws nothing else and covers the layer bounds exactly.
    backdrop.fillsBoundsUniformly = uniformFill
    CompositionLocalProvider(
        LocalGlassBackdrop provides backdrop,
        LocalControlLensHostBackdrop provides backdrop,
        LocalBlurBackdrop provides backdrop,
    ) {
        Box(modifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop, reuseContent = true)
                    .trackBackdropPosition(backdrop),
            ) {
                sampledContent(backdrop)
            }
            overlayContent(backdrop)
        }
    }
}

fun Modifier.glassBackdropSource(backdrop: LayerBackdrop): Modifier = layerBackdrop(backdrop)

fun Modifier.glassBackdropSource(backdrop: LayerBackdrop, maxCaptureHeight: Dp): Modifier =
    layerBackdrop(backdrop, reuseContent = false, maxCaptureHeight = maxCaptureHeight)

/** Weak values prevent modifier callbacks from retaining their backdrop keys and detached trees. */
private val backdropSourcePositions = WeakHashMap<LayerBackdrop, WeakReference<LayoutCoordinates>>()
private val backdropSourceFrames = WeakHashMap<LayerBackdrop, State<Int>>()

/** Attach next to a [layerBackdrop] recording so dialog-window glass can locate the source. */
fun Modifier.trackBackdropPosition(backdrop: LayerBackdrop, frameVersion: State<Int>? = null): Modifier {
    frameVersion?.let { backdropSourceFrames[backdrop] = it }
    return onGloballyPositioned { coordinates ->
        if (coordinates.isAttached) {
            backdropSourcePositions[backdrop] = WeakReference(coordinates)
        }
    }
}

/**
 * Samples a [LayerBackdrop] that was recorded in another window (e.g. app content from a
 * dialog/sheet window). LayerBackdrop maps coordinates with localPositionOf, which cannot
 * cross compose owners and silently yields a wrong offset there, so glass in a dialog
 * samples nothing. Map through screen coordinates so ancestor transforms, including
 * predictive-back scaling, are preserved across windows.
 */
class CrossWindowBackdrop(
    private val source: LayerBackdrop,
    private val rasterized: GraphicsLayer? = null,
    private val renderScale: Float = 1f,
    private val captureHeight: Dp? = null,
    private val sourceFrame: State<Int>? = null,
    private val captureFromTop: Boolean = false,
    private val captureDensity: Density? = null,
    private val onObserveSource: (() -> (() -> Unit))? = null,
) : Backdrop {

    private val sourceToGlass = Matrix()
    private val screenToGlass = Matrix()
    private var recordedSourceSize = IntSize.Zero
    private var recordedSourceRevision = -1L
    private var recordedSourceFrame: Int? = null

    override val isCoordinatesDependent: Boolean get() = true

    override fun observeSourceChanges(observer: () -> Unit): () -> Unit {
        val stopObserving = source.observeSourceChanges(observer)
        val release = onObserveSource?.invoke() ?: return stopObserving
        return {
            stopObserving()
            release()
        }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) = drawSource(density, coordinates, refreshRaster = true)

    internal fun DrawScope.drawSource(
        density: Density,
        coordinates: LayoutCoordinates?,
        refreshRaster: Boolean,
    ) {
        val glassCoordinates = coordinates ?: return
        if (!glassCoordinates.isAttached) return
        val sourceCoordinates = backdropSourcePositions[source]?.get()?.takeIf { it.isAttached } ?: return
        // A window draw includes foreground changes isolated in child graphics layers.
        val crossWindow = glassCoordinates.findRootCoordinates() !== sourceCoordinates.findRootCoordinates()
        val frame = if (crossWindow && !refreshRaster && recordedSourceFrame != null) {
            recordedSourceFrame
        } else if (crossWindow) {
            (sourceFrame ?: backdropSourceFrames[source])?.value
        } else null
        val sourceSize = source.graphicsLayer.size
        val captureRows = captureHeight?.let {
            with(captureDensity ?: density) { it.roundToPx() }.coerceIn(0, sourceSize.height)
        } ?: sourceSize.height
        val captureTop = if (captureFromTop) 0 else sourceSize.height - captureRows
        val layer = rasterized?.also { cached ->
            val bufferSize = IntSize(
                ceil(sourceSize.width * renderScale).toInt(),
                ceil(captureRows * renderScale).toInt(),
            )
            if (bufferSize.width <= 0 || bufferSize.height <= 0) return
            if (cached.size != bufferSize || recordedSourceSize != sourceSize ||
                recordedSourceRevision != source.recordingRevision ||
                (frame != null && recordedSourceFrame != frame)
            ) {
                cached.clip = true
                cached.compositingStrategy = CompositingStrategy.Offscreen
                traceGlasmioRender({ "Glasmio.Backdrop.raster ${bufferSize.width}x${bufferSize.height} y=$captureTop" }) {
                    cached.setGlassBounds(bufferSize)
                    cached.record(bufferSize) {
                        withTransform({
                            scale(renderScale, renderScale, Offset.Zero)
                            translate(0f, -captureTop.toFloat())
                        }) { drawLayer(source.graphicsLayer) }
                    }
                }
                recordedSourceSize = sourceSize
                recordedSourceRevision = source.recordingRevision
                recordedSourceFrame = frame
            }
        } ?: source.graphicsLayer
        // Include ancestor scale/translation so the sampled page stays screen-anchored
        // while the sheet shrinks during predictive back. This also includes layerBlock.
        sourceToGlass.reset()
        sourceCoordinates.transformToScreen(sourceToGlass)
        screenToGlass.reset()
        glassCoordinates.transformToScreen(screenToGlass)
        screenToGlass.invert()
        sourceToGlass *= screenToGlass
        withTransform({
            transform(sourceToGlass)
            translate(0f, captureTop.toFloat())
            if (rasterized != null) scale(1f / renderScale, 1f / renderScale, Offset.Zero)
        }) {
            drawLayer(layer)
        }
    }
}

/**
 * Wraps a [LayerBackdrop] for glass rendered in a separate window (dialog/sheet).
 * Non-layer backdrops pass through unchanged.
 */
@Composable
fun rememberCrossWindowBackdrop(backdrop: Backdrop): Backdrop = remember(backdrop) {
    if (backdrop is LayerBackdrop) CrossWindowBackdrop(backdrop) else backdrop
}

/** Samples from a stable host while only the glass outline follows its animated layer. */
@Composable
fun rememberStationaryBackdrop(
    backdrop: Backdrop,
    samplingCoordinates: () -> LayoutCoordinates?,
): Backdrop {
    val source = rememberCrossWindowBackdrop(backdrop)
    return remember(source, samplingCoordinates) { StationaryBackdrop(source, samplingCoordinates) }
}

private class StationaryBackdrop(
    private val source: Backdrop,
    private val samplingCoordinates: () -> LayoutCoordinates?,
) : Backdrop {
    private val layerScope = GraphicsLayerBlockScope()
    private val inverseLayer = Matrix()

    override val isCoordinatesDependent: Boolean get() = true

    override fun observeSourceChanges(observer: () -> Unit): () -> Unit = source.observeSourceChanges(observer)

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val host = samplingCoordinates()?.takeIf { it.isAttached } ?: return
        inverseLayer.reset()
        if (layerBlock != null) {
            // Evaluate the live block during recording as well as graphicsLayer updates.
            // This observes animation state and avoids reading an OwnedLayer matrix that
            // may still contain the previous frame's scale or moving pivot.
            layerScope.reset(density, Size(host.size.width.toFloat(), host.size.height.toFloat()))
            layerBlock(layerScope)
            inverseLayer.resetToPivotedTransform(
                pivotX = layerScope.size.width * layerScope.transformOrigin.pivotFractionX,
                pivotY = layerScope.size.height * layerScope.transformOrigin.pivotFractionY,
                translationX = layerScope.translationX,
                translationY = layerScope.translationY,
                rotationX = layerScope.rotationX,
                rotationY = layerScope.rotationY,
                rotationZ = layerScope.rotationZ,
                scaleX = layerScope.scaleX,
                scaleY = layerScope.scaleY,
            )
            inverseLayer.invert()
        }
        withTransform({ transform(inverseLayer) }) {
            // The host sits outside the animated layer. Passing null prevents source
            // backdrops from applying the same inverse transform a second time.
            with(source) { drawBackdrop(density, host, null) }
        }
    }
}

/** Share a live, flattened player source between modal glass and its small glass controls. */
@Composable
fun rememberRasterizedBackdrop(source: LayerBackdrop, enabled: Boolean = true): Backdrop {
    val rasterized = rememberGraphicsLayer()
    val sourceFrame = remember(source) { mutableIntStateOf(0) }
    DisposableEffect(source, enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        var frame = 0
        onDispose(source.observeSourceChanges { sourceFrame.intValue = ++frame })
    }
    return remember(source, rasterized, sourceFrame) {
        CrossWindowBackdrop(source, rasterized, renderScale = 0.25f, sourceFrame = sourceFrame)
    }
}

/**
 * Share rasterized page regions between glass consumers instead of replaying the display
 * list (including nested blur and navigation layers) for every lens. This is a live layer
 * reference: source changes invalidate the GPU cache even when the recording is unchanged.
 * Only sampled pixels use half resolution; text, glass outlines and highlights stay native.
 */
@Composable
fun rememberSharedGlassBackdrop(base: Backdrop, source: LayerBackdrop): Backdrop {
    val full = rememberGraphicsLayer()
    val top = rememberGraphicsLayer()
    val bottom = rememberGraphicsLayer()
    val density = LocalDensity.current
    return remember(base, source, full, top, bottom, density) {
        SharedGlassBackdrop(base, source, full, bottom, topRaster = top, captureDensity = density)
    }
}

/**
 * Skia records the sampled layers directly. Give a modal private full/edge recordings when
 * needed instead of exporting Android hardware buffers or reading pixels back from the CPU.
 */
@Composable
fun rememberDetachedSharedGlassBackdrop(backdrop: Backdrop, enabled: () -> Boolean): Backdrop {
    val shared = backdrop as? SharedGlassBackdrop ?: return backdrop
    if (!enabled()) return backdrop
    val full = rememberGraphicsLayer()
    val top = rememberGraphicsLayer()
    val bottom = rememberGraphicsLayer()
    return remember(shared, full, top, bottom) { shared.withPrivateLayers(full, top, bottom) }
}

internal fun Backdrop.sharedGlassRecordingSignature(consumer: LayoutCoordinates, region: Rect): Any? =
    (this as? SharedGlassBackdrop)?.recordingSignature(consumer, region)

/** A morph records in root coordinates, but only needs pixels inside its capture viewport. */
interface ViewportBackdrop : Backdrop {
    fun DrawScope.drawViewport(density: Density, coordinates: LayoutCoordinates, viewport: Rect)
}

/** Only these final wrappers map actual coordinates without evaluating the layer block. */
internal fun Backdrop.hasBuiltInGlassLayerBlockIndependentSource(): Boolean = when (this) {
    is CrossWindowBackdrop -> true
    is SharedGlassBackdrop -> hasLayerBlockIndependentBase()
    is SettledBackdrop -> hasLayerBlockIndependentSource()
    else -> false
}

private val EdgeCaptureHeight = 240.dp

private class SharedGlassBackdrop(
    private val base: Backdrop,
    private val source: LayerBackdrop,
    fullRaster: GraphicsLayer?,
    bottomRaster: GraphicsLayer?,
    topRaster: GraphicsLayer? = null,
    private val captureDensity: Density? = null,
) : ViewportBackdrop {
    private val full: CrossWindowBackdrop = CrossWindowBackdrop(source, fullRaster, renderScale = 0.5f)
    private val top: CrossWindowBackdrop? = topRaster?.let {
        CrossWindowBackdrop(source, it, renderScale = 0.5f, captureHeight = EdgeCaptureHeight,
            captureFromTop = true, captureDensity = captureDensity)
    }
    private val bottom: CrossWindowBackdrop = CrossWindowBackdrop(
        source, bottomRaster, renderScale = 0.5f, captureHeight = EdgeCaptureHeight,
        captureDensity = captureDensity,
    )

    fun withPrivateLayers(full: GraphicsLayer, top: GraphicsLayer, bottom: GraphicsLayer) =
        SharedGlassBackdrop(base, source, full, bottom, topRaster = top, captureDensity = captureDensity)

    internal fun hasLayerBlockIndependentBase(): Boolean = base.hasBuiltInLayerBlockIndependentSource()

    override val isCoordinatesDependent: Boolean get() = true

    override fun observeSourceChanges(observer: () -> Unit): () -> Unit {
        if (base === source) return source.observeSourceChanges(observer)
        val baseObservation = base.observeSourceChanges(observer)
        val sourceObservation = source.observeSourceChanges(observer)
        return { baseObservation(); sourceObservation() }
    }

    fun recordingSignature(consumer: LayoutCoordinates, region: Rect): Any? {
        if (base !== source) return null
        val recorded = backdropSourcePositions[source]?.get()?.takeIf { it.isAttached } ?: return null
        if (!consumer.isAttached || recorded.findRootCoordinates() !== consumer.findRootCoordinates()) return null
        return source.recordingSignature(consumer, region)
    }

    internal fun boundedSamples(coordinates: LayoutCoordinates, logicalSize: Size): Rect? {
        val lower = base.boundedSampleRegion(coordinates, logicalSize) ?: return null
        val recorded = backdropSourcePositions[source]?.get()?.takeIf { it.isAttached } ?: return null
        if (!coordinates.isAttached || recorded.findRootCoordinates() !== coordinates.findRootCoordinates() ||
            recorded.size != source.graphicsLayer.size) return null
        // Both private rasterized sources are clipped to their physical buffer. The bottom band
        // never extends above the full source. Ceil and linear filtering can reach its outer texel.
        sampleToConsumer.reset()
        recorded.transformToScreen(sampleToConsumer)
        screenToConsumerBounds.reset()
        coordinates.transformToScreen(screenToConsumerBounds)
        screenToConsumerBounds.invert()
        sampleToConsumer *= screenToConsumerBounds
        if (!sampleToConsumer.isUnitTranslation()) return null
        val upper = sampleToConsumer.map(Rect(-4f, -4f, recorded.size.width + 4f, recorded.size.height + 4f))
        return Rect(minOf(lower.left, upper.left), minOf(lower.top, upper.top),
            maxOf(lower.right, upper.right), maxOf(lower.bottom, upper.bottom))
    }

    private val sampleToConsumer = Matrix()
    private val screenToConsumerBounds = Matrix()

    private fun sample(density: Density, coordinates: LayoutCoordinates?, viewport: Rect): Backdrop {
        if (coordinates?.isAttached != true) return full
        if (source.snapshotTransformIn(coordinates, sampleToConsumer.values) == null) return full
        sampleToConsumer.invert()
        val bounds = sampleToConsumer.map(viewport)
        if (!bounds.top.isFinite() || !bounds.bottom.isFinite()) return full
        val sourceDensity = captureDensity ?: density
        val bandHeight = with(sourceDensity) { EdgeCaptureHeight.roundToPx() }
        val padding = with(sourceDensity) { 48.dp.toPx() }
        // Leave room for the lens and its blur support outside the visible viewport.
        if (top != null && bounds.bottom + padding <= bandHeight) return top
        val bandTop = source.graphicsLayer.size.height - bandHeight
        return if (bounds.top - padding >= bandTop) bottom else full
    }

    private fun DrawScope.drawSample(
        density: Density,
        coordinates: LayoutCoordinates?,
        viewport: Rect,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val selected = sample(density, coordinates, viewport)
        traceGlasmioRender({
            when (selected) {
                top -> "Glasmio.Backdrop.Replay.Top"
                bottom -> "Glasmio.Backdrop.Replay.Bottom"
                else -> "Glasmio.Backdrop.Replay.Full"
            }
        }) {
            with(selected) { drawBackdrop(density, coordinates, layerBlock) }
        }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        if (base !== source) with(base) { drawBackdrop(density, coordinates, layerBlock) }
        drawSample(density, coordinates, Rect(Offset.Zero, size), layerBlock)
    }

    override fun DrawScope.drawViewport(
        density: Density,
        coordinates: LayoutCoordinates,
        viewport: Rect,
    ) {
        if (base !== source) with(base) { drawBackdrop(density, coordinates, null) }
        drawSample(density, coordinates, viewport, null)
    }
}

internal fun Backdrop.boundedSampleRegion(coordinates: LayoutCoordinates, logicalSize: Size): Rect? = when {
    this is LayerBackdrop -> boundedSamples(coordinates)
    this is SharedGlassBackdrop -> boundedSamples(coordinates, logicalSize)
    isLocalColorFill() -> Rect(Offset.Zero, logicalSize)
    else -> null
}
