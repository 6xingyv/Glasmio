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
import io.github.neoruaa.glasmio.glass.render.backdrops.recordOwnedUniformBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.preservesContent
import io.github.neoruaa.glasmio.glass.render.backdrops.recordingSignature
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.internal.traceGlasmioRender
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor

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
) = BackdropHost(modifier, uniformColor = Color.Unspecified, bounded = false, sampledContent, overlayContent)

/** When requested, each material samples within the source bounds, including after later layer changes. */
@Composable
fun GlasmioBackdropHost(
    sampledContentClipped: Boolean,
    modifier: Modifier = Modifier,
    sampledContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) = BackdropHost(modifier, uniformColor = Color.Unspecified, bounded = sampledContentClipped, sampledContent, overlayContent)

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
) = BackdropHost(modifier, uniformColor = sampledColor, bounded = false, { Box(Modifier.fillMaxSize().background(sampledColor)) }, overlayContent)

@Composable
private fun BackdropHost(
    modifier: Modifier,
    uniformColor: Color,
    bounded: Boolean,
    sampledContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
    overlayContent: @Composable BoxScope.(LayerBackdrop) -> Unit,
) {
    val backdrop = if (bounded) rememberBoundedLayerBackdrop() else rememberLayerBackdrop()
    // The fill draws nothing else and covers the layer bounds exactly.
    backdrop.fillsBoundsUniformly = uniformColor != Color.Unspecified
    val opticalBackdrop = rememberPrivateWindowOpticsBehind(backdrop)
    CompositionLocalProvider(
        LocalGlassBackdrop provides opticalBackdrop,
        LocalControlLensHostBackdrop provides opticalBackdrop,
        LocalBlurBackdrop provides opticalBackdrop,
    ) {
        Box(modifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (uniformColor == Color.Unspecified) Modifier.layerBackdrop(backdrop, reuseContent = true)
                        else Modifier.recordOwnedUniformBackdrop(backdrop, uniformColor)
                    )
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

// Skiko may scale the desktop origin when transformToScreen is called on a
// shrinking page. Within one Compose tree, stay in the common ancestor's space.
private fun Matrix.tryLocalTransform(source: LayoutCoordinates, consumer: LayoutCoordinates): Boolean =
    try {
        consumer.transformFrom(source, this)
        values.all { it.isFinite() }
    } catch (_: Exception) {
        // Detached or custom LayoutCoordinates may not support transformFrom.
        false
    }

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

    /** Same-scene only: an exported frame/copy from another root needs its original draw path. */
    internal fun morphEndpointSignature(
        root: LayoutCoordinates,
        density: Density,
        allowSharedRaster: Boolean = false,
    ): MorphEndpointSignature? {
        if (!source.recordsContent || !source.graphicsLayer.preservesContent() ||
            (rasterized != null && !allowSharedRaster) || !root.isAttached) return null
        val origin = backdropSourcePositions[source]?.get()?.takeIf { it.isAttached } ?: return null
        if (origin.findRootCoordinates() !== root) return null
        val sourceSize = source.graphicsLayer.size
        if (sourceSize.width <= 0 || sourceSize.height <= 0) return null
        val captureRows = captureHeight?.let {
            with(captureDensity ?: density) { it.roundToPx() }.coerceIn(0, sourceSize.height)
        } ?: sourceSize.height
        if (captureRows <= 0) return null
        return try {
            // Use the current same-root renderer's mapping and sample phase.
            // If that path would fall back to screen conversion, do not cache.
            sourceToGlass.reset()
            if (!sourceToGlass.tryLocalTransform(origin, root) || !sourceToGlass.values.all { it.isFinite() }) null
            else MorphEndpointSignature(
                layer = rasterized ?: source.graphicsLayer,
                coordinate = origin,
                revision = source.recordingRevision,
                sourceSize = sourceSize,
                coordinateSize = origin.size,
                captureRows = captureRows,
                captureTop = if (captureFromTop) 0 else sourceSize.height - captureRows,
                renderScale = if (rasterized == null) 1f else renderScale,
                transform = sourceToGlass.values.copyOf(),
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun DrawScope.drawSource(
        density: Density,
        coordinates: LayoutCoordinates?,
        refreshRaster: Boolean,
        scopedTiles: SharedBackdropTiles? = null,
        inputWindow: Rect? = null,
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
        if (scopedTiles != null && inputWindow != null && rasterized != null &&
            !crossWindow && renderScale == .5f
        ) {
            sourceToGlass.reset()
            val localMapping = sourceToGlass.tryLocalTransform(sourceCoordinates, glassCoordinates)
            val x = sourceToGlass.values[12]
            val y = sourceToGlass.values[13]
            // Do not change pixels for fractional translation, off-axis transforms,
            // cross-window capture, or a source with nonstandard recording bounds.
            if (localMapping && sourceCoordinates.size == sourceSize && sourceToGlass.isUnitTranslation() &&
                x == floor(x) && y == floor(y)
            ) {
                val key = sharedBackdropTile(
                    sourceSize, captureTop, captureRows, inputWindow.translate(Offset(-x, -y)),
                )
                if (key != null) {
                    val cropped = scopedTiles.acquire(this, source, key) { clipped, extent -> clipped.setGlassBounds(extent) }
                    if (cropped != null) {
                        withTransform({
                            transform(sourceToGlass)
                            translate(key.logicalLeft, key.logicalTop)
                            scale(2f, 2f, Offset.Zero)
                        }) { drawLayer(cropped) }
                        return
                    }
                }
            }
        }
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
        // Different Compose roots (including separate owners on the same HWND) need
        // screen coordinates. Attached custom coordinates can lack transformFrom too.
        if (crossWindow || !sourceToGlass.tryLocalTransform(sourceCoordinates, glassCoordinates)) {
            if (!sourceCoordinates.isAttached || !glassCoordinates.isAttached) return
            sourceToGlass.reset()
            sourceCoordinates.transformToScreen(sourceToGlass)
            screenToGlass.reset()
            glassCoordinates.transformToScreen(screenToGlass)
            screenToGlass.invert()
            sourceToGlass *= screenToGlass
        }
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
    val tile0 = rememberGraphicsLayer()
    val tile1 = rememberGraphicsLayer()
    val tile2 = rememberGraphicsLayer()
    val tiles = remember(tile0, tile1, tile2) { SharedBackdropTiles(listOf(tile0, tile1, tile2)) }
    val density = LocalDensity.current
    return remember(base, source, full, top, bottom, density) {
        SharedGlassBackdrop(base, source, full, bottom, scopedTiles = tiles, topRaster = top, captureDensity = density)
    }
}

/**
 * Skia records the sampled layers directly. Give a modal private full/edge recordings when
 * needed instead of exporting Android hardware buffers or reading pixels back from the CPU.
 */
@Composable
fun rememberDetachedSharedGlassBackdrop(backdrop: Backdrop, enabled: () -> Boolean): Backdrop {
    val optical = backdrop as? PrivateWindowOpticsBackdrop
    val shared = (optical?.app ?: backdrop) as? SharedGlassBackdrop ?: return backdrop
    if (!enabled()) return backdrop
    val full = rememberGraphicsLayer()
    val top = rememberGraphicsLayer()
    val bottom = rememberGraphicsLayer()
    return remember(optical, shared, full, top, bottom) {
        val detached = shared.withPrivateLayers(full, top, bottom)
        if (optical == null) detached else PrivateWindowOpticsBackdrop(optical.lower, detached)
    }
}

/** Draw only the complete, padded input footprint of a built-in filter. */
internal fun DrawScope.drawScopedSharedGlassSource(
    backdrop: Backdrop,
    density: Density,
    coordinates: LayoutCoordinates,
    inputWindow: Rect,
): Boolean = when (backdrop) {
    is SharedGlassBackdrop -> with(backdrop) { drawScoped(density, coordinates, inputWindow) }
    is PrivateWindowOpticsBackdrop -> backdrop.drawScoped(this, density, coordinates, inputWindow)
    else -> false
}

internal fun Backdrop.sharedGlassRecordingSignature(consumer: LayoutCoordinates, region: Rect): Any? = when (this) {
    is SharedGlassBackdrop -> recordingSignature(consumer, region)
    is PrivateWindowOpticsBackdrop -> scopedRecordingSignature(consumer, region)
    else -> null
}

/**
 * Keep the lower optical source at its existing scale/phase. Only its already-recorded layer
 * is replayed into the consumer's padded recording. The upper source may use a half-scale
 * tile, but its phase is the one chosen by the original SharedGlassBackdrop draw.
 */
private fun PrivateWindowOpticsBackdrop.canScope(
    consumer: LayoutCoordinates,
    shared: SharedGlassBackdrop,
): Boolean {
    val optical = lower as? LayerBackdrop ?: return false
    return optical.hasAlignedOpticalRecording(consumer, scopeTransform) &&
        shared.hasAlignedRecording(consumer, scopeTransform)
}

private fun PrivateWindowOpticsBackdrop.scopedRecordingSignature(consumer: LayoutCoordinates, region: Rect): Any? {
    val shared = app as? SharedGlassBackdrop ?: return null
    val optical = lower as? LayerBackdrop ?: return null
    if (!canScope(consumer, shared)) return null
    val opticalTransform = optical.recordingSignature(consumer, region) ?: return null
    val upper = shared.scopedRecordingSignature(consumer, region) ?: return null
    return OpticalSharedRecordingSignature(optical, optical.recordingRevision, optical.graphicsLayer.size,
        opticalTransform, upper, region)
}

private data class OpticalSharedRecordingSignature(
    val layer: LayerBackdrop,
    val revision: Long,
    val size: IntSize,
    val transform: Any,
    val upper: Any,
    val region: Rect,
)

private fun LayerBackdrop.hasAlignedOpticalRecording(consumer: LayoutCoordinates, scratch: Matrix): Boolean {
    val origin = layerCoordinates?.takeIf { it.isAttached } ?: return false
    if (!consumer.isAttached || origin.findRootCoordinates() !== consumer.findRootCoordinates() ||
        origin.size != graphicsLayer.size || origin.size.width <= 0 || origin.size.height <= 0 ||
        !graphicsLayer.preservesContent()
    ) return false
    scratch.reset()
    if (!scratch.tryLocalTransform(origin, consumer) || !scratch.isUnitTranslation()) return false
    return scratch.values[12] == floor(scratch.values[12]) && scratch.values[13] == floor(scratch.values[13])
}

private fun PrivateWindowOpticsBackdrop.drawScoped(
    scope: DrawScope,
    density: Density,
    coordinates: LayoutCoordinates,
    inputWindow: Rect,
): Boolean {
    val shared = app as? SharedGlassBackdrop ?: return false
    if (!canScope(coordinates, shared)) return false
    with(scope) {
        with(lower) { drawBackdrop(density, coordinates, null) }
        // A saturated slot set or unsupported tile falls back to the exact original band.
        if (!with(shared) { drawScoped(density, coordinates, inputWindow) }) {
            with(shared) { drawBackdrop(density, coordinates, null) }
        }
    }
    return true
}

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
    private val scopedTiles: SharedBackdropTiles? = null,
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

    fun hasAlignedRecording(consumer: LayoutCoordinates, scratch: Matrix): Boolean =
        base === source && scopedTiles != null && source.recordsContent &&
            source.hasAlignedOpticalRecording(consumer, scratch)

    fun scopedRecordingSignature(consumer: LayoutCoordinates, region: Rect): Any? {
        val transform = recordingSignature(consumer, region) ?: return null
        return listOf(source, source.recordingRevision, source.graphicsLayer.size, transform)
    }

    internal fun boundedSamples(coordinates: LayoutCoordinates, logicalSize: Size): Rect? {
        val lower = base.boundedSampleRegion(coordinates, logicalSize) ?: return null
        val recorded = backdropSourcePositions[source]?.get()?.takeIf { it.isAttached } ?: return null
        if (!coordinates.isAttached || recorded.findRootCoordinates() !== coordinates.findRootCoordinates() ||
            recorded.size != source.graphicsLayer.size) return null
        // Both private rasterized sources are clipped to their physical buffer. The bottom band
        // never extends above the full source. Ceil and linear filtering can reach its outer texel.
        sampleToConsumer.reset()
        // Same-root only (guarded above); use the same mapping as drawSource.
        if (!sampleToConsumer.tryLocalTransform(recorded, coordinates)) return null
        if (!sampleToConsumer.isUnitTranslation()) return null
        val upper = sampleToConsumer.map(Rect(-4f, -4f, recorded.size.width + 4f, recorded.size.height + 4f))
        return Rect(minOf(lower.left, upper.left), minOf(lower.top, upper.top),
            maxOf(lower.right, upper.right), maxOf(lower.bottom, upper.bottom))
    }

    private val sampleToConsumer = Matrix()

    private fun sample(density: Density, coordinates: LayoutCoordinates?, viewport: Rect): CrossWindowBackdrop {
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

    fun morphEndpointSignature(root: LayoutCoordinates, density: Density, viewport: Rect): MorphEndpointSignature? {
        // A separate base backdrop can execute arbitrary draw code. In Bell's navigation
        // shared source the base is the source itself and the only draw is the selected tile.
        if (base !== source) return null
        return sample(density, root, viewport).morphEndpointSignature(root, density, allowSharedRaster = true)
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

    fun DrawScope.drawScoped(density: Density, coordinates: LayoutCoordinates, inputWindow: Rect): Boolean {
        if (base !== source || scopedTiles == null || !source.recordsContent ||
            !source.graphicsLayer.preservesContent()) return false
        // Preserve which original full/top/bottom band the default draw would
        // select. A bottom band's sampling phase does not have to match the full raster.
        val selected = sample(density, coordinates, Rect(Offset.Zero, size))
        with(selected) { drawSource(density, coordinates, true, scopedTiles, inputWindow) }
        return true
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

/**
 * Only sources with fully described draw commands opt in. External callbacks and unknown
 * scene wrappers keep the old replay. The display-list dependency remains live for child layers.
 */
internal fun Backdrop.morphEndpointSignature(
    root: LayoutCoordinates, density: Density, viewport: Rect,
): Any? = when (this) {
    is LayerBackdrop -> morphRecordedEndpointSignature(root, allowOpticalUnderlay = false)
    is SharedGlassBackdrop -> morphEndpointSignature(root, density, viewport)
    is PrivateWindowOpticsBackdrop -> {
        // This wrapper uses drawBackdrop (not drawViewport) for both children.
        // A nested SharedGlassBackdrop therefore selects its whole-scene source.
        val full = Rect(Offset.Zero, Size(root.size.width.toFloat(), root.size.height.toFloat()))
        // The private underlay is a LayerBackdrop with an explicit capture draw
        // callback. Replay still draws only its already-recorded GraphicsLayer;
        // the callback runs on source recording and bumps recordingRevision.
        val lowerKey = (lower as? LayerBackdrop)?.morphRecordedEndpointSignature(root, allowOpticalUnderlay = true)
        val appKey = app.morphEndpointSignature(root, density, full)
        if (lowerKey == null || appKey == null) null else lowerKey to appKey
    }
    is CrossWindowBackdrop -> morphEndpointSignature(root, density)
    is SettledBackdrop -> morphEndpointSignature(root, density, viewport)
    else -> null
}

private fun LayerBackdrop.morphRecordedEndpointSignature(
    root: LayoutCoordinates,
    allowOpticalUnderlay: Boolean,
): MorphEndpointSignature? {
    val origin = layerCoordinates ?: return null
    if (!origin.isAttached || (!recordsContent && !allowOpticalUnderlay) || !graphicsLayer.preservesContent() ||
        origin.findRootCoordinates() !== root || graphicsLayer.size.width <= 0 || graphicsLayer.size.height <= 0
    ) return null
    val transform = FloatArray(16)
    return snapshotTransformIn(root, transform)?.let { extent ->
        MorphEndpointSignature(graphicsLayer, origin, recordingRevision, graphicsLayer.size,
            extent, 0, 0, 1f, transform)
    }
}

internal class MorphEndpointSignature(
    private val layer: GraphicsLayer,
    private val coordinate: LayoutCoordinates,
    private val revision: Long,
    private val sourceSize: IntSize,
    private val coordinateSize: IntSize,
    private val captureRows: Int,
    private val captureTop: Int,
    private val renderScale: Float,
    private val transform: FloatArray,
) {
    override fun equals(other: Any?): Boolean =
        other is MorphEndpointSignature && layer === other.layer && coordinate === other.coordinate &&
            revision == other.revision && sourceSize == other.sourceSize && coordinateSize == other.coordinateSize &&
            captureRows == other.captureRows && captureTop == other.captureTop && renderScale == other.renderScale &&
            transform.contentEquals(other.transform)

    override fun hashCode(): Int {
        var hash = System.identityHashCode(layer)
        hash = 31 * hash + System.identityHashCode(coordinate)
        hash = 31 * hash + revision.hashCode()
        hash = 31 * hash + sourceSize.hashCode()
        hash = 31 * hash + coordinateSize.hashCode()
        hash = 31 * hash + captureRows
        hash = 31 * hash + captureTop
        hash = 31 * hash + renderScale.hashCode()
        return 31 * hash + transform.contentHashCode()
    }
}

internal fun Backdrop.boundedSampleRegion(coordinates: LayoutCoordinates, logicalSize: Size): Rect? = when {
    this is LayerBackdrop -> boundedSamples(coordinates)
    this is SharedGlassBackdrop -> boundedSamples(coordinates, logicalSize)
    isLocalColorFill() -> Rect(Offset.Zero, logicalSize)
    else -> null
}
