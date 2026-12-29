// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
/*
 * Refraction math adapted from AndroidLiquidGlass, Copyright 2025 Kyant.
 * Licensed under the Apache License, Version 2.0.
 * https://www.apache.org/licenses/LICENSE-2.0
 */
package io.github.neoruaa.glasmio.glass

import io.github.neoruaa.glasmio.glass.render.internal.DesktopGlassLayers

import androidx.compose.ui.graphics.skiaImageFilter

import org.jetbrains.skia.ImageFilter
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.TileMode
import io.github.neoruaa.glasmio.glass.render.skiaEffect
import io.github.neoruaa.glasmio.glass.render.skiaBlur
import io.github.neoruaa.glasmio.glass.render.skiaColor
import io.github.neoruaa.glasmio.glass.render.SkiaProgram
import io.github.neoruaa.glasmio.glass.render.supportsSkiaBlenders
import io.github.neoruaa.glasmio.glass.render.isRenderEffectSupported

import io.github.neoruaa.glasmio.glass.render.isRuntimeShaderSupported
import io.github.neoruaa.glasmio.glass.render.internal.traceGlasmioRender
import io.github.neoruaa.glasmio.glass.render.internal.withFullHardwareBacking
import io.github.neoruaa.glasmio.glass.render.internal.FilterOutputInset
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.icons.*
import io.github.neoruaa.glasmio.glass.render.optics.NativeGlassSdfFunctions
import io.github.neoruaa.glasmio.glass.render.optics.NativeGlassRefractionFunctions
import io.github.neoruaa.glasmio.glass.render.optics.NativeGlassSpectralFunctions
import io.github.neoruaa.glasmio.glass.render.optics.CustomGlassChromaticFunctions
import io.github.neoruaa.glasmio.glass.render.BackdropEffectScopeImpl
import io.github.neoruaa.glasmio.glass.render.highlight.NativeCasdfHighlightMaskFunctions
import io.github.neoruaa.glasmio.glass.render.highlight.NativeGlassEdgeFunctions
import io.github.neoruaa.glasmio.glass.render.highlight.NativeVibrantColorMatrixBlender
import io.github.neoruaa.glasmio.glass.render.highlight.Highlight
import io.github.neoruaa.glasmio.glass.render.highlight.HighlightStyle

import org.jetbrains.skia.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.PressHighlightRenderer

// Sample and soft material fields share this scale. Keep moving outlines, optical
// highlights and foreground at native resolution while reducing filter bandwidth.
private const val DefaultGlassRenderScale = 0.5f

@Composable
fun rememberGlassMorphRenderer(
    backdrop: Backdrop,
    active: Boolean,
    blurRadius: Dp = 5.dp,
    renderScale: Float = DefaultGlassRenderScale,
    programs: LiquidMenuShaderPrograms? = null,
    materialPreset: NavigationGlassMaterial? = null,
    isDark: Boolean = false,
    darkFraction: Float = if (isDark) 1f else 0f,
): GlassMorphRenderer {
    val density = LocalDensity.current
    val appearance = LocalGlassAppearance.current
    val view = LocalWindowInfo.current
    val graphicsContext = LocalGraphicsContext.current
    val source = rememberGraphicsLayer()
    val refracted = rememberGraphicsLayer()
    val material = rememberGraphicsLayer()
    val atlasProducer = rememberGraphicsLayer()
    val atlasBacking = rememberGraphicsLayer()
    val materialDark = materialPreset != null && isDark
    val renderer = remember(backdrop, density, blurRadius, renderScale, source, refracted, material, appearance, programs, materialPreset, materialDark) {
        GlassMorphRenderer(backdrop, density, blurRadius, renderScale, source, refracted, material, appearance, programs, materialPreset, materialDark)
    }
    val colorManagement = remember(view) { { false } }
    val headroom = remember(view) { { 1f } }
    renderer.presentationDarkFraction = darkFraction.coerceIn(0f, 1f)
    renderer.configureAtlasLayers(atlasProducer, atlasBacking, colorManagement, headroom, graphicsContext)
    DisposableEffect(renderer, active) {
        // Keep shaders/layers across endpoints, but never reuse an old capture when a new
        // transition starts after scrolling, changing pages, or updating the backdrop.
        if (active) renderer.invalidateRecording()
        onDispose { }
    }
    DisposableEffect(renderer) {
        onDispose { renderer.release() }
    }
    return renderer
}

/** One active menu per anchor; compile its mutable shader builders before the first tap. */

class LiquidMenuShaderPrograms {
    init { LiquidMenuNativeField.warmUp() }
    val refraction by lazy { SkiaProgram(TransitionRefractionShader) }
    val highlight by lazy { SkiaProgram(TransitionHighlightShader) }
    val portal = SkiaProgram(LiquidMenuPortalShader)
}

/** Fixed-size source/effect layers shared by the player sheet and home control morphs. */
class GlassMorphRenderer(
    private val backdrop: Backdrop,
    private val density: Density,
    blurRadius: Dp,
    private val renderScale: Float,
    private val source: GraphicsLayer,
    private val refracted: GraphicsLayer,
    private val material: GraphicsLayer,
    private val appearance: GlassAppearance,
    programs: LiquidMenuShaderPrograms? = null,
    private val materialPreset: NavigationGlassMaterial? = null,
    private val materialDark: Boolean = false,
) {
    internal var backdropRootOverride: (() -> LayoutCoordinates?)? = null

    // Hosts remember this renderer while inactive; most never morph. Compile each program on its
    // first use. Shared menu programs already exist and keep their original release binding.
    private val shaderDelegate = lazy(LazyThreadSafetyMode.NONE) {
        if (isRuntimeShaderSupported() && appearance.usesRefraction) programs?.refraction ?: SkiaProgram(TransitionRefractionShader) else null
    }
    private val shader by shaderDelegate
    private val highlightDelegate = lazy(LazyThreadSafetyMode.NONE) {
        if (isRuntimeShaderSupported()) programs?.highlight ?: SkiaProgram(TransitionHighlightShader) else null
    }
    private val highlight by highlightDelegate
    private val highlightPaint by lazy(LazyThreadSafetyMode.NONE) { Paint().apply { isAntiAlias = true } }
    private val highlightBlender = if (supportsSkiaBlenders()) NativeVibrantColorMatrixBlender() else null
    private var sampledHighlight: Highlight? = null
    private var sampledHighlightAlpha = Float.NaN
    private val pressLight = PressHighlightRenderer()
    private val innerShadowsDelegate = lazy(LazyThreadSafetyMode.NONE) { NavigationInnerShadowRenderer(renderScale = renderScale) }
    private val innerShadows by innerShadowsDelegate
    private var nativeRecipe: NavigationMaterialRecipe? = null
    internal var presentationDarkFraction: Float = if (materialDark) 1f else 0f
    private var nativeRecipeDarkFraction = Float.NaN
    private var nativeRecipeDark = materialDark
    private var nativeRecipeTint: Color? = null
    private var nativeRecipeMultiplier = Float.NaN
    private val untintedRecipes = arrayOfNulls<NavigationMaterialRecipe>(10)
    private val dropShadow = NavigationDropShadowRenderer(
        renderScale = minOf(renderScale, 0.5f),
        cacheBlurResult = true,
        shadowRadius = materialPreset?.shadowRadius ?: 15.dp,
        shadowOffsetY = materialPreset?.shadowOffsetY ?: 8.dp,
        shadowAlpha = materialPreset?.let { if (materialDark) it.darkShadowAlpha else it.lightShadowAlpha } ?: 0.02f,
        useNativeProfile = true,
        nativeMaterial = materialPreset,
    )
    private val sourceDropShadowDelegate = lazy(LazyThreadSafetyMode.NONE) {
        NavigationDropShadowRenderer(
            renderScale = 0.5f,
            cacheBlurResult = true,
            useNativeProfile = true,
        )
    }
    private val sourceDropShadow by sourceDropShadowDelegate
    // The effect is a snapshot of the shader's default uniforms; create both together, before
    // any later uniform write, exactly as the eager construction did.
    private val shadowLift by lazy(LazyThreadSafetyMode.NONE) {
        if (isRuntimeShaderSupported() && appearance.usesBackdrop) SkiaProgram(NavigationShadowLiftShader).let { it to skiaEffect(it, "content") }
        else null
    }
    private val reusableOutlinePath = Path()
    private var materialWidth = 0
    private var materialHeight = 0
    private var recordedViewport: Rect? = null
    private var recordedMainBackdrop: Backdrop? = null
    private var recordedAnchorBackdrop: Backdrop? = null
    private var recordedBackdropProgress = 1f
    private val backdropBlendPaint by lazy(LazyThreadSafetyMode.NONE) { ComposePaint() }
    private var morphEndpointContext: GraphicsContext? = null
    private val anchorEndpointRecording = MorphEndpointRecording()
    private val destinationEndpointRecording = MorphEndpointRecording()

    private class MorphEndpointKey(
        val sample: Backdrop,
        val root: LayoutCoordinates,
        val recordingBounds: IntRect,
        val signature: Any,
        val density: Float,
        val fontScale: Float,
        val direction: LayoutDirection,
    ) {
        override fun equals(other: Any?): Boolean =
            other is MorphEndpointKey && sample === other.sample && root === other.root &&
                recordingBounds == other.recordingBounds && signature == other.signature &&
                density == other.density && fontScale == other.fontScale && direction == other.direction

        override fun hashCode(): Int {
            var hash = System.identityHashCode(sample)
            hash = 31 * hash + System.identityHashCode(root)
            hash = 31 * hash + recordingBounds.hashCode()
            hash = 31 * hash + signature.hashCode()
            hash = 31 * hash + density.hashCode()
            hash = 31 * hash + fontScale.hashCode()
            return 31 * hash + direction.hashCode()
        }
    }

    private class MorphEndpointRecording {
        var layer: GraphicsLayer? = null
        var key: MorphEndpointKey? = null

        fun release(context: GraphicsContext?) {
            layer?.let { context?.releaseGraphicsLayer(it) }
            layer = null
            key = null
        }
    }

    private fun morphEndpointKey(
        sample: Backdrop, root: LayoutCoordinates, viewport: Rect, direction: LayoutDirection,
    ): MorphEndpointKey? {
        if (morphEndpointContext == null || !root.isAttached || root.size.width <= 0 || root.size.height <= 0) return null
        // Nested Skia Drawables advertise their nominal bounds even with clip=false.
        // Include the original unscaled optical ROI and its bleed at the window edge.
        // Keep the old path for extraordinary/custom captures instead of allocating
        // an unbounded endpoint, and never clip the optical ROI to the viewport.
        val maxBleed = with(density) { 512.dp.toPx() }
        if (!viewport.left.isFinite() || !viewport.top.isFinite() || !viewport.right.isFinite() ||
            !viewport.bottom.isFinite() || viewport.left < -maxBleed || viewport.top < -maxBleed ||
            viewport.right > root.size.width + maxBleed || viewport.bottom > root.size.height + maxBleed) return null
        val bounds = IntRect(
            minOf(0, floor(viewport.left).toInt()),
            minOf(0, floor(viewport.top).toInt()),
            maxOf(root.size.width, ceil(viewport.right).toInt()),
            maxOf(root.size.height, ceil(viewport.bottom).toInt()),
        )
        val signature = sample.morphEndpointSignature(root, density, viewport) ?: return null
        return MorphEndpointKey(sample, root, bounds, signature, density.density, density.fontScale, direction)
    }

    private fun DrawScope.drawMorphEndpoint(
        sample: Backdrop, root: LayoutCoordinates, viewport: Rect,
        recording: MorphEndpointRecording? = null, key: MorphEndpointKey? = null,
    ) {
        fun DrawScope.drawRaw() {
            if (sample is ViewportBackdrop) {
                with(sample) { drawViewport(this@GlassMorphRenderer.density, root, viewport) }
            } else {
                with(sample) { drawBackdrop(this@GlassMorphRenderer.density, root, null) }
            }
        }

        val context = morphEndpointContext
        if (recording == null || key == null || context == null) {
            recording?.key = null
            drawRaw()
            return
        }
        val layer = recording.layer ?: context.createGraphicsLayer().also { recording.layer = it }
        if (recording.key != key) {
            // No clip, opacity, color filter or offscreen strategy on this wrapper.
            // The original scaled viewport and saveLayer still own clipping and blend.
            val bounds = key.recordingBounds
            val extent = IntSize(bounds.width, bounds.height)
            traceGlasmioRender({ "Glasmio.Morph.endpoint.record ${extent.width}x${extent.height}" }) {
                layer.record(this@GlassMorphRenderer.density, key.direction, extent) {
                    val previousSize = drawContext.size
                    drawContext.size = Size(root.size.width.toFloat(), root.size.height.toFloat())
                    try {
                        translate(-bounds.left.toFloat(), -bounds.top.toFloat()) { drawRaw() }
                    } finally {
                        drawContext.size = previousSize
                    }
                }
            }
            recording.key = key
        }
        val bounds = key.recordingBounds
        translate(bounds.left.toFloat(), bounds.top.toFloat()) { drawLayer(layer) }
    }
    private var recordedBackdropRevision: Int? = null
    private val sourceColorEffect = if (appearance.usesBackdrop) {
        skiaColor(
            androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(1.5f) }).asSkiaColorFilter(),
        )
    } else null
    private var sourceEffectRadius = blurRadius
    private var sourceUsesNativeMaterial = false
    private var sourceUsesNativeFilter = false
    private var sourceEffect = createSourceEffect(blurRadius)
    private val desktopLayers = DesktopGlassLayers()
    private val nativeFilterScope = MorphNativeFilterScope()
    private var atlasPasses: NativeGlassAtlasPasses? = null
    private var atlasProducer: GraphicsLayer? = null
    private var atlasBacking: GraphicsLayer? = null
    private val refractedBacking = RetainedBackingSize()
    private val completedBacking = RetainedBackingSize()
    private var atlasInputActive = false
    private data class PackedMaterialRecording(
        val target: GraphicsLayer,
        val opticalLayer: GraphicsLayer,
        val base: IntSize,
        val packedSize: IntSize,
        val opticalOutput: Rect,
        val cropOrigin: Offset,
        val optRect: IntRect,
        val menuInset: Int,
        val density: Float,
        val fontScale: Float,
        val direction: LayoutDirection,
    )
    private var packedMaterialRecording: PackedMaterialRecording? = null
    private var atlasColorManagement: () -> Boolean = { false }
    private var atlasHeadroom: () -> Float = { 1f }

    internal fun configureAtlasLayers(producer: GraphicsLayer, backing: GraphicsLayer, colorManagement: () -> Boolean,
        headroom: () -> Float, graphicsContext: GraphicsContext) {
        if (morphEndpointContext !== graphicsContext) {
            anchorEndpointRecording.release(morphEndpointContext)
            destinationEndpointRecording.release(morphEndpointContext)
            morphEndpointContext = graphicsContext
        }
        if (atlasPasses == null) atlasPasses = NativeGlassAtlasPasses(graphicsContext)
        atlasProducer = producer
        atlasBacking = backing
        atlasColorManagement = colorManagement
        atlasHeadroom = headroom
    }

    private fun createSourceEffect(blurRadius: Dp): androidx.compose.ui.graphics.RenderEffect? {
        if (!appearance.usesBackdrop) return null
        if (sourceUsesNativeFilter) return null
        val color = sourceColorEffect.takeUnless { sourceUsesNativeMaterial }
        val blur = with(density) { blurRadius.toPx() } * renderScale
        return (if (blur > 0f) {
            if (color != null) skiaBlur(blur, blur, TileMode.Clamp, color)
            else skiaBlur(blur, blur, TileMode.Clamp)
        } else color)?.asComposeRenderEffect()
    }

    internal fun materialEffect(isDark: Boolean, alpha: Float = 1f): ImageFilter =
        innerShadows.materialEffect(resolveRecipe(isDark, null, 1.25f), alpha)

    internal fun drawDropShadow(scope: DrawScope, shape: Shape, bounds: Rect, alpha: Float, cutout: Path? = null) {
        val field = if (isRuntimeShaderSupported()) nativeMorphShadowField(shape) else null
        dropShadow.draw(scope, shape, bounds, alpha, field, cutout = cutout)
    }

    internal fun paintMaterial(scope: DrawScope, isDark: Boolean, material: NavigationGlassMaterial?, alpha: Float) {
        val index = (material?.ordinal ?: 4) * 2 + if (isDark) 1 else 0
        val diffusion = appearance.resolvedGlassDiffusion
        val recipe = if (presentationDarkFraction > 0f && presentationDarkFraction < 1f)
            NavigationMaterialRecipe.resolve(presentationDarkFraction, material, glassDiffusion = diffusion)
        else untintedRecipes[index] ?: NavigationMaterialRecipe.resolve(isDark, material, glassDiffusion = diffusion)
            .also { untintedRecipes[index] = it }
        if (!innerShadows.paintMaterial(scope, recipe, alpha)) {
            scope.drawNavigationGlassMaterial(Color.Transparent, isDark, material = material, alpha = alpha)
        }
    }

    private fun resolveRecipe(isDark: Boolean, tint: Color?, multiplier: Float): NavigationMaterialRecipe {
        val diffusion = appearance.resolvedGlassDiffusion
        if (nativeRecipe == null || nativeRecipeDark != isDark || nativeRecipeDarkFraction != presentationDarkFraction ||
            nativeRecipe?.glassDiffusion != diffusion || nativeRecipeTint != tint || nativeRecipeMultiplier != multiplier
        ) {
            nativeRecipe = NavigationMaterialRecipe.resolve(
                presentationDarkFraction, materialPreset, materialTint = tint, alphaMultiplier = multiplier,
                glassDiffusion = diffusion,
            )
            nativeRecipeDarkFraction = presentationDarkFraction
            nativeRecipeDark = isDark
            nativeRecipeTint = tint
            nativeRecipeMultiplier = multiplier
        }
        return requireNotNull(nativeRecipe)
    }

    /** Keep the recorded source and native shader objects while its material frost changes. */
    internal fun updateBlurRadius(blurRadius: Dp) {
        if (sourceEffectRadius == blurRadius) return
        sourceEffectRadius = blurRadius
        sourceEffect = createSourceEffect(blurRadius)
        source.renderEffect = sourceEffect
    }

    fun invalidateRecording() {
        anchorEndpointRecording.key = null
        destinationEndpointRecording.key = null
        recordedViewport = null
        packedMaterialRecording = null
    }

    fun release() {
        anchorEndpointRecording.release(morphEndpointContext)
        destinationEndpointRecording.release(morphEndpointContext)
        morphEndpointContext = null
        desktopLayers.clear()
        if (isRuntimeShaderSupported() && shaderDelegate.isInitialized()) shader?.let { bindLiquidMenuField(it, null) }
        if (isRuntimeShaderSupported() && highlightDelegate.isInitialized()) {
            highlight?.let { bindLiquidMenuField(it, null) }
        }
        if (innerShadowsDelegate.isInitialized()) innerShadows.release()
        dropShadow.release()
        if (sourceDropShadowDelegate.isInitialized()) sourceDropShadow.release()
        nativeFilterScope.reset()
        atlasPasses?.release()
        atlasPasses = null
        refractedBacking.reset()
        completedBacking.reset()
        packedMaterialRecording = null
    }

    internal fun canCompleteDirectlyWithAlpha(
        isDark: Boolean,
        isHardwareAccelerated: Boolean,
    ): Boolean {
        if (!isRuntimeShaderSupported() || !appearance.usesBackdrop || !appearance.usesRefraction ||
            NativeGlassAtlasBackingCopy || atlasProducer == null || atlasBacking == null ||
            !isHardwareAccelerated
        ) return false
        return !resolveRecipe(isDark, null, 1.25f).hasTintMatrix()
    }

    /**
     * For a smooth menu, use the same radii for the outline and its optical field.
     * Fit each lobe's horizontal and vertical radii to its current half-width and half-height.
     */
    fun draw(
        scope: DrawScope,
        coordinates: LayoutCoordinates,
        viewport: Rect,
        origin: Offset,
        bounds: Rect,
        radius: Float,
        shape: Shape,
        tint: Color,
        highlightAlpha: Float,
        tintMultiplier: Float = 1.25f,
        refractionHeight: Dp = Dp.Unspecified,
        refractionAmount: Dp = Dp.Unspecified,
        navigationOutline: Boolean = true,
        navigationMaterial: Boolean = false,
        dropShadowAlpha: Float = 0f,
        isDark: Boolean = false,
        sampleScale: Offset = Offset(1f, 1f),
        cornerRadii: Offset? = null,
        lensBounds: Rect? = null,
        secondaryLensBounds: Rect? = null,
        secondaryLensRadii: Offset? = null,
        lensSmoothing: Float = 0f,
        menuField: LiquidMenuFieldTexture? = null,
        pressHighlight: GlassPressHighlight? = null,
        pressHighlightBounds: Rect? = null,
        outlinePath: Path? = null,
        materialTint: Color? = null,
        materialPaint: (DrawScope.() -> Unit)? = null,
        shadowLiftProgress: Float = 1f,
        innerShadowProgress: Float = 1f,
        materialEffect: ImageFilter? = null,
        innerShadowBurnProgress: Float? = null,
        sourceFilterMaterial: NavigationGlassMaterial? = null,
        sourceFilterProgress: Float? = null,
        pressTint: Color? = null,
        pressClear: Boolean? = null,
        pressIsDark: Boolean? = null,
        additionalOptics: Boolean = false,
        sourceNativeMaterial: GlassMaterialSource? = null,
        outputAlpha: Float = 1f,
        anchorBackdrop: Backdrop? = null,
    ) = with(scope) {
        if (bounds.isEmpty || viewport.isEmpty) return@with
        val customOptics = refractionHeight.value.isFinite() || refractionAmount.value.isFinite()
        val nativeBackgroundFilter = isRuntimeShaderSupported() && navigationMaterial && appearance.usesBackdrop
        val usesNativeMaterial = navigationMaterial || materialEffect != null
        if (sourceUsesNativeMaterial != usesNativeMaterial || sourceUsesNativeFilter != nativeBackgroundFilter) {
            sourceUsesNativeMaterial = usesNativeMaterial
            sourceUsesNativeFilter = nativeBackgroundFilter
            sourceEffect = createSourceEffect(sourceEffectRadius)
            recordedViewport = null
        }
        val recipe = if (nativeBackgroundFilter && materialPaint == null)
            resolveRecipe(isDark, materialTint, tintMultiplier) else null
        val completeNativeMaterial = nativeBackgroundFilter && !NativeGlassAtlasBackingCopy &&
            atlasProducer != null && atlasBacking != null &&
            (sourceNativeMaterial != null || (recipe != null && materialEffect == null))
        val targetRecipe = if (completeNativeMaterial) (recipe ?: resolveRecipe(isDark, materialTint, tintMultiplier)) else null
        val sourceRecipe = sourceNativeMaterial?.recipe
        val decoupleCompleteShadow = completeNativeMaterial && (menuField != null ||
            (targetRecipe?.hasTintMatrix() != true && sourceRecipe?.hasTintMatrix() != true))
        val progress = sourceFilterProgress?.coerceIn(0f, 1f) ?: 1f
        // The last part of the morph resolves back to the button's native edge
        // normals. The radial mix belongs to the moving menu, not to the idle control.
        val menuStyle = if (menuField != null && sourceRecipe != null) (progress / .1f).coerceIn(0f, 1f) else 1f
        val sourceDarkFraction = sourceRecipe?.darkFraction ?: presentationDarkFraction
        val opticalDarkFraction = if (menuStyle < 1f) {
            sourceDarkFraction + (presentationDarkFraction - sourceDarkFraction) * menuStyle
        } else presentationDarkFraction
        val recordedLayoutDirection = layoutDirection
        val path = outlinePath ?: reusableOutlinePath.apply {
            rewind()
            when (val outline = shape.createOutline(bounds.size, layoutDirection, this@with)) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
            translate(bounds.topLeft)
        }
        val sourceOffset = origin - viewport.topLeft
        val effectScale = Offset(sampleScale.x * renderScale, sampleScale.y * renderScale)
        val effectOffset = sourceOffset * renderScale
        val effectOrigin = Offset(
            (sourceOffset.x + bounds.left * sampleScale.x) * renderScale,
            (sourceOffset.y + bounds.top * sampleScale.y) * renderScale,
        )
        val contourField = cornerRadii != null || secondaryLensBounds != null || menuField != null

        fun fieldAdapter(scale: Offset, offset: Offset, fieldOrigin: Offset, anchorOptics: Boolean = false): NativeGlassFilterField {
            val primary = lensBounds ?: bounds
            val secondary = secondaryLensBounds ?: primary
            return NativeGlassFilterField(MorphGlassFieldShader) { program ->
                program.setFloatUniform("nativeFieldOrigin", fieldOrigin.x, fieldOrigin.y)
                program.setFloatUniform("center", offset.x + primary.center.x * scale.x, offset.y + primary.center.y * scale.y)
                program.setFloatUniform("halfSize", primary.width * scale.x * .5f, primary.height * scale.y * .5f)
                program.setFloatUniform("cornerRadii", (cornerRadii?.x ?: radius) * scale.x, (cornerRadii?.y ?: radius) * scale.y)
                program.setFloatUniform("secondaryEnabled", if (secondaryLensBounds == null) 0f else 1f)
                program.setFloatUniform("secondaryCenter", offset.x + secondary.center.x * scale.x, offset.y + secondary.center.y * scale.y)
                program.setFloatUniform("secondaryHalfSize", secondary.width * scale.x * .5f, secondary.height * scale.y * .5f)
                program.setFloatUniform("secondaryRadii", (secondaryLensRadii?.x ?: radius) * scale.x, (secondaryLensRadii?.y ?: radius) * scale.y)
                program.setFloatUniform("smoothing", lensSmoothing * minOf(scale.x, scale.y))
                program.setFloatUniform("shapeNormalMix", .5f * menuStyle)
                program.setFloatUniform("anchorOpticsMix", if (anchorOptics && secondaryLensBounds != null) 1f - menuStyle else 0f)
                bindLiquidMenuField(program, menuField, scale, offset)
            }
        }
        val filterField = if (isRuntimeShaderSupported() && contourField)
            fieldAdapter(effectScale, effectOffset, effectOrigin, anchorOptics = true) else null
        val fuseTransitionRefraction = completeNativeMaterial && (customOptics || additionalOptics) &&
            appearance.usesRefraction && menuField != null && cornerRadii != null && filterField != null &&
            isRenderEffectSupported()
        val edgeField = if (isRuntimeShaderSupported() && contourField) fieldAdapter(Offset(1f, 1f), Offset.Zero, bounds.topLeft) else null
        // The analytic shadow field is sampled over a larger region. Its interior
        // is not the visible outline when the menu contour is rounded or smoothed.
        val shadowCutout = path.takeIf { menuField != null }
        if (!completeNativeMaterial) {
            if (dropShadowAlpha > 0f) drawDropShadow(this, shape, bounds, dropShadowAlpha, shadowCutout)
        } else if (decoupleCompleteShadow) {
            if (sourceRecipe != null && secondaryLensBounds != null && progress < 1f) {
                val originalExtent = sourceNativeMaterial.minimumDimension.takeIf { it.isFinite() }
                    ?: secondaryLensBounds.size.minDimension / scope.density
                val sourceProfile = navigationNativeShadowProfile(originalExtent, sourceFilterMaterial)
                if (sourceProfile.radius > 0f && sourceProfile.opacity > 0f) {
                    val radii = secondaryLensRadii ?: Offset(radius, radius)
                    val sourceShape = androidx.compose.foundation.shape.RoundedCornerShape(minOf(radii.x, radii.y))
                    sourceDropShadow.draw(this, sourceShape, secondaryLensBounds, 1f - progress, null, sourceProfile, cutout = path)
                }
            }
            if (dropShadowAlpha > 0f) {
                val targetProfile = navigationNativeShadowProfile(bounds.size.minDimension / scope.density, materialPreset)
                val rx = cornerRadii?.x ?: radius
                val ry = cornerRadii?.y ?: radius
                if (secondaryLensBounds == null && abs(rx - ry) <= 0.01f) {
                    dropShadow.draw(this, shape, lensBounds ?: bounds, dropShadowAlpha,
                        field = null, profileOverride = targetProfile, uniformCornerRadius = rx, cutout = shadowCutout)
                } else {
                    dropShadow.draw(this, shape, bounds, dropShadowAlpha, edgeField, profileOverride = targetProfile, cutout = shadowCutout)
                }
            }
        }
        val refreshableSource = (backdrop as? SettledBackdrop)?.takeIf { it.canRefresh }
        val revision = refreshableSource?.revision
        val viewportChanged = recordedViewport != viewport
        val anchorSample = anchorBackdrop?.takeIf { progress < 1f }
        val backdropProgress = if (anchorSample == null) 1f else progress
        val backdropChanged = recordedMainBackdrop !== backdrop ||
            recordedAnchorBackdrop !== anchorSample || recordedBackdropProgress != backdropProgress
        // A drag may redraw the menu with the same backdrop. Only recapture live menu
        // sources when the viewport moves or the presenting window publishes new pixels.
        val sourceChanged = revision != null &&
            (refreshableSource?.refreshWhileMoving != true || revision != recordedBackdropRevision)
        val root = backdropRootOverride?.invoke()?.takeIf { it.isAttached } ?: coordinates.findRootCoordinates()
        val mixing = appearance.usesBackdrop && anchorSample != null && backdropProgress != 0f
        val anchorKey = if (mixing && anchorSample != null) {
            morphEndpointKey(anchorSample, root, viewport, recordedLayoutDirection)
        } else null
        val destinationKey = if (mixing) {
            morphEndpointKey(backdrop, root, viewport, recordedLayoutDirection)
        } else null
        val endpointsChanged = mixing && (anchorEndpointRecording.key != anchorKey ||
            destinationEndpointRecording.key != destinationKey)
        if (appearance.usesBackdrop && (viewportChanged || backdropChanged || sourceChanged || endpointsChanged)) {
            val bufferSize = IntSize(
                ceil(viewport.width * renderScale).toInt(),
                ceil(viewport.height * renderScale).toInt(),
            )
            traceGlasmioRender({
                "Glasmio.Morph.capture ${bufferSize.width}x${bufferSize.height} scale=$renderScale" +
                    " viewport=$viewportChanged backdrop=$backdropChanged source=$sourceChanged"
            }) {}
            // The source display list contains the entire page. Its logical size alone
            // does not clip that list: bound both offscreen passes to the capture band.
            source.clip = true
            refracted.clip = true
            source.renderEffect = sourceEffect
            desktopLayers.record(source,
                density = this@GlassMorphRenderer.density,
                layoutDirection = recordedLayoutDirection,
                size = bufferSize,
            ) {
                withTransform({
                    scale(renderScale, renderScale, Offset.Zero)
                    translate(-viewport.left, -viewport.top)
                }) {
                    // CanvasBackdrop also reads DrawScope.size. Record in root coordinates
                    // so its base fill and every LayerBackdrop cover the same capture band.
                    val previousSize = drawContext.size
                    drawContext.size = Size(root.size.width.toFloat(), root.size.height.toFloat())
                    try {
                        when {
                            anchorSample == null -> drawMorphEndpoint(backdrop, root, viewport)
                            backdropProgress == 0f -> drawMorphEndpoint(anchorSample, root, viewport)
                            else -> {
                                // Interpolate the raw premultiplied samples in the
                                // existing capture band, then apply one glass filter.
                                val canvas = drawContext.canvas
                                backdropBlendPaint.alpha = 1f - backdropProgress
                                backdropBlendPaint.blendMode = BlendMode.SrcOver
                                canvas.saveLayer(viewport, backdropBlendPaint)
                                try {
                                    drawMorphEndpoint(anchorSample, root, viewport, anchorEndpointRecording, anchorKey)
                                } finally {
                                    canvas.restore()
                                }
                                backdropBlendPaint.alpha = backdropProgress
                                backdropBlendPaint.blendMode = BlendMode.Plus
                                canvas.saveLayer(viewport, backdropBlendPaint)
                                try {
                                    drawMorphEndpoint(backdrop, root, viewport, destinationEndpointRecording, destinationKey)
                                } finally {
                                    canvas.restore()
                                }
                            }
                        }
                    } finally {
                        drawContext.size = previousSize
                    }
                }
            }
            if (viewportChanged) {
                desktopLayers.record(refracted,
                    density = this@GlassMorphRenderer.density,
                    layoutDirection = recordedLayoutDirection,
                    size = bufferSize,
                ) { drawLayer(source) }
            }
            recordedViewport = viewport
            recordedMainBackdrop = backdrop
            recordedAnchorBackdrop = anchorSample
            recordedBackdropProgress = backdropProgress
            recordedBackdropRevision = revision
        }
        if (!mixing) {
            anchorEndpointRecording.release(morphEndpointContext)
            destinationEndpointRecording.release(morphEndpointContext)
        }
        val clearFraction = if (sourceFilterProgress == null) {
            if (materialPreset == NavigationGlassMaterial.Clear) 1f else 0f
        } else if (sourceFilterMaterial == NavigationGlassMaterial.Clear) 1f - sourceFilterProgress else 0f
        val extent = bounds.size.minDimension / scope.density
        val anchorExtent = sourceNativeMaterial?.minimumDimension?.takeIf(Float::isFinite) ?: extent
        val opticalExtent = anchorExtent + (extent - anchorExtent) * menuStyle
        val geometry = if (sourceFilterProgress == null) navigationGlassGeometryProfile(extent, materialPreset)
        else navigationGlassMorphProfile(opticalExtent, sourceFilterMaterial, materialPreset, sourceFilterProgress)
        val lensHeight = if (refractionHeight.value.isFinite()) with(scope) { refractionHeight.toPx() } else geometry.innerHeight * scope.density
        val lensAmount = if (refractionAmount.value.isFinite()) with(scope) { refractionAmount.toPx() } else geometry.innerAmount * scope.density
        val nativeBackgroundEffect = if (nativeBackgroundFilter) {
            val transformScale = minOf(sampleScale.x, sampleScale.y)
            nativeFilterScope.configure(this, shape,
                Size(bounds.width * sampleScale.x * renderScale, bounds.height * sampleScale.y * renderScale),
                scope.density * transformScale * renderScale)
            nativeFilterScope.supportsRetainedOpticalStage = completeNativeMaterial && !customOptics &&
                isRenderEffectSupported()
            nativeFilterScope.colorManagedNativeGlass = atlasColorManagement()
            nativeFilterScope.nativeGlassHeadroom = atlasHeadroom()
            nativeFilterScope.apply {
                nativeNavigationGlassFilter(
                    profile = geometry,
                    isDark = isDark,
                    darkFraction = opticalDarkFraction,
                    blurRadius = with(scope) { sourceEffectRadius.toPx() } * transformScale * renderScale,
                    refractionEnabled = appearance.usesRefraction && (!customOptics || additionalOptics),
                    clear = sourceFilterProgress == null && materialPreset == NavigationGlassMaterial.Clear,
                    sourceOrigin = effectOrigin,
                    sourceSize = Size(viewport.width * renderScale, viewport.height * renderScale),
                    useAtlas = DefaultNativeGlassAtlas && atlasProducer != null && (!NativeGlassAtlasBackingCopy || atlasBacking != null),
                    field = filterField,
                    fillFraction = if (sourceFilterProgress != null && sourceFilterMaterial == NavigationGlassMaterial.Clear)
                        sourceFilterProgress else 1f,
                    outerOpacityMultiplier = if (sourceFilterProgress != null && sourceFilterMaterial == NavigationGlassMaterial.Clear)
                        sourceFilterProgress else 1f,
                    glassDiffusion = appearance.resolvedGlassDiffusion,
                    // Split Stage A (mip optical sampling) and Stage B (7-ray aberration + dual completion)
                    // into two compact programs: QGLC compile time scales superlinearly with IR size, so
                    // fusing both stages into pairedMenuShader caused 160-217ms single-frame stalls.
                    pairedMenu = null,
                )
            }
            nativeFilterScope.renderEffect?.skiaImageFilter
        } else null
        val mipAtlas = nativeFilterScope.materializedMipAtlas.takeIf { nativeBackgroundFilter }
        val atlasEffects = nativeFilterScope.materializedInputEffects.takeIf { nativeBackgroundFilter }.orEmpty()
        val passes = atlasPasses
        val backing = atlasBacking
        val pairedMenu = false
        val menuInset = 0
        if ((mipAtlas != null || atlasEffects.isNotEmpty()) && passes != null && (!NativeGlassAtlasBackingCopy || backing != null)) {
            val atlasSize = requireNotNull(nativeFilterScope.effectTextureSize)
            val producer = if (mipAtlas != null) passes.recordPyramid(mipAtlas,
                record = { layer, extent, draw ->
                    desktopLayers.record(layer, density = this@GlassMorphRenderer.density,
                        layoutDirection = recordedLayoutDirection, size = extent, block = draw)
                }, sourceBlock = { drawLayer(source) },
                sourceLayer = source, recordingScope = this) else {
                var previous = source
                for (pass in passes.layers(atlasEffects)) {
                    val input = previous
                    desktopLayers.record(pass, density = this@GlassMorphRenderer.density,
                        layoutDirection = recordedLayoutDirection, size = atlasSize) { drawLayer(input) }
                    previous = pass
                }
                previous
            }
            if (NativeGlassAtlasBackingCopy && backing != null) {
                backing.clip = true
                backing.compositingStrategy = CompositingStrategy.Offscreen
                backing.renderEffect = null
                desktopLayers.record(backing, density = this@GlassMorphRenderer.density,
                    layoutDirection = recordedLayoutDirection, size = atlasSize) { drawLayer(producer) }
                desktopLayers.record(refracted, density = this@GlassMorphRenderer.density,
                    layoutDirection = recordedLayoutDirection, size = atlasSize) { drawLayer(backing) }
            } else {
                // The plain SDR optical pass reads only its own mip rectangles, also when its
                // private backing extends past the logical atlas. Keep subsequent draw clips.
                val opticalInput = if (supportsSkiaBlenders() &&
                    (fuseTransitionRefraction || (filterField == null && !customOptics)) && mipAtlas != null &&
                    completeNativeMaterial && isRenderEffectSupported())
                    refractedBacking.resolve(atlasSize, alignTo64 = true, inset = menuInset)
                else atlasSize
                desktopLayers.record(refracted, density = this@GlassMorphRenderer.density,
                    layoutDirection = recordedLayoutDirection, size = opticalInput) { drawLayer(producer) }
            }
            atlasInputActive = true
        } else if (atlasInputActive) {
            desktopLayers.record(refracted, density = this@GlassMorphRenderer.density,
                layoutDirection = recordedLayoutDirection,
                size = IntSize(ceil(viewport.width * renderScale).toInt(), ceil(viewport.height * renderScale).toInt())) {
                drawLayer(source)
            }
            atlasInputActive = false
        }
        // Keep the A texture barrier; eligible menus evaluate B in final completion.
        // Capability stays present at zero amount, without initializing the unused B builder.
        val shader: SkiaProgram? = if (!fuseTransitionRefraction && (!nativeBackgroundFilter || customOptics))
            this@GlassMorphRenderer.shader else null
        val refractionEffect = if (isRuntimeShaderSupported() && shader != null) {
            val opticalBounds = lensBounds ?: bounds
            val sampleBounds = Rect(
                sourceOffset.x + opticalBounds.left * sampleScale.x,
                sourceOffset.y + opticalBounds.top * sampleScale.y,
                sourceOffset.x + opticalBounds.right * sampleScale.x,
                sourceOffset.y + opticalBounds.bottom * sampleScale.y,
            )
            shader.setFloatUniform("center", sampleBounds.center.x * renderScale, sampleBounds.center.y * renderScale)
            shader.setFloatUniform("halfSize", sampleBounds.width * renderScale / 2f, sampleBounds.height * renderScale / 2f)
            shader.setFloatUniform("radius", radius * minOf(sampleScale.x, sampleScale.y) * renderScale)
            shader.setFloatUniform("ellipticalCorners", if (cornerRadii != null) 1f else 0f)
            shader.setFloatUniform("cornerRadii",
                (cornerRadii?.x ?: radius) * sampleScale.x * renderScale,
                (cornerRadii?.y ?: radius) * sampleScale.y * renderScale,
            )
            shader.setFloatUniform("secondaryEnabled", if (secondaryLensBounds != null) 1f else 0f)
            val secondary = secondaryLensBounds ?: opticalBounds
            shader.setFloatUniform("secondaryCenter",
                (sourceOffset.x + secondary.center.x * sampleScale.x) * renderScale,
                (sourceOffset.y + secondary.center.y * sampleScale.y) * renderScale,
            )
            shader.setFloatUniform("secondaryHalfSize", secondary.width * sampleScale.x * renderScale / 2f, secondary.height * sampleScale.y * renderScale / 2f)
            shader.setFloatUniform("secondaryRadii", (secondaryLensRadii?.x ?: radius) * sampleScale.x * renderScale, (secondaryLensRadii?.y ?: radius) * sampleScale.y * renderScale)
            shader.setFloatUniform("smoothing", lensSmoothing * minOf(sampleScale.x, sampleScale.y) * renderScale)
            bindLiquidMenuField(shader, menuField,
                coordinateScale = Offset(sampleScale.x * renderScale, sampleScale.y * renderScale),
                coordinateOffset = sourceOffset * renderScale,
            )
            shader.setFloatUniform("sampleExtent", ceil(viewport.width * renderScale), ceil(viewport.height * renderScale))
            shader.setFloatUniform("drawingBounds",
                (sourceOffset.x + bounds.left * sampleScale.x) * renderScale - 1f,
                (sourceOffset.y + bounds.top * sampleScale.y) * renderScale - 1f,
                (sourceOffset.x + bounds.right * sampleScale.x) * renderScale + 1f,
                (sourceOffset.y + bounds.bottom * sampleScale.y) * renderScale + 1f,
            )
            shader.setFloatUniform("height", lensHeight * renderScale)
            shader.setFloatUniform("amount", -lensAmount * renderScale)
            shader.setFloatUniform("outerHeight", if (customOptics) 0f else geometry.outerHeight * scope.density * renderScale)
            shader.setFloatUniform("outerAmount", if (customOptics) 0f else geometry.outerAmount * scope.density * renderScale)
            shader.setFloatUniform("refractionOpacity", .6f)
            shader.setFloatUniform("refractionEdgeWidth", scope.density * renderScale)
            shader.setFloatUniform("chromatic", if (customOptics) 1f else 0f)
            skiaEffect(shader, "content")
        } else null
        val liftProgress = shadowLiftProgress.coerceIn(0f, 1f)
        val opticalEffect = if (nativeBackgroundEffect != null && refractionEffect != null)
            ImageFilter.makeCompose(refractionEffect, nativeBackgroundEffect) else nativeBackgroundEffect ?: refractionEffect
        val shadowLift = if (!usesNativeMaterial && navigationMaterial && !isDark) this@GlassMorphRenderer.shadowLift else null
        val sampledEffect = if (isRuntimeShaderSupported() && shadowLift != null && liftProgress > 0f) {
            shadowLift.first.setFloatUniform("suppression", 1f - liftProgress)
            if (opticalEffect != null) ImageFilter.makeCompose(shadowLift.second, opticalEffect)
            else shadowLift.second
        } else opticalEffect
        val highlightOpacity = highlightAlpha.coerceIn(0f, 1f)
        if (sampledHighlightAlpha != highlightOpacity) {
            sampledHighlight = Highlight(alpha = highlightOpacity, style = HighlightStyle.Default())
            sampledHighlightAlpha = highlightOpacity
        }
        val colorEffect = if (completeNativeMaterial) null else if (isRuntimeShaderSupported() && !supportsSkiaBlenders() && nativeBackgroundFilter) {
            val edge = innerShadows.materialEffect(recipe ?: resolveRecipe(isDark, materialTint, tintMultiplier),
                alpha = if (materialEffect == null) 1f else 0f,
                minimumDimension = bounds.size.minDimension / scope.density,
                shape = shape, size = nativeFilterScope.size, density = nativeFilterScope,
                layoutDirection = layoutDirection, origin = effectOrigin, field = filterField,
                clearFraction = clearFraction, highlight = sampledHighlight,
                highlightClearFraction = clearFraction)
            if (materialEffect != null) ImageFilter.makeCompose(edge, materialEffect) else edge
        } else materialEffect
        refracted.renderEffect = (if (colorEffect != null && sampledEffect != null)
            ImageFilter.makeCompose(colorEffect, sampledEffect) else colorEffect ?: sampledEffect)?.asComposeRenderEffect()

        desktopLayers.bind(refracted, refracted.size)
        if (navigationOutline && !navigationMaterial) {
            val sideExpansion = 1.4.dp.toPx()
            withTransform({
                scale((bounds.width + sideExpansion) / bounds.width, 1f, bounds.center)
            }) {
                drawPath(path, Color(0xFF3F3F3F).copy(alpha = GlassBoxShadowAlpha))
            }
            drawPath(path, Color(0xFF6E6E6E).copy(alpha = GlassBoxShadowAlpha), style = Stroke(0.65.dp.toPx()))
        }
        val highlight = if (completeNativeMaterial) null else this@GlassMorphRenderer.highlight
        if (isRuntimeShaderSupported() && highlight != null) {
            val opticalHighlightBounds = lensBounds ?: bounds
            highlight.setFloatUniform("center", opticalHighlightBounds.center.x, opticalHighlightBounds.center.y)
            highlight.setFloatUniform("halfSize", opticalHighlightBounds.width / 2f, opticalHighlightBounds.height / 2f)
            highlight.setFloatUniform("radius", radius)
            highlight.setFloatUniform("ellipticalCorners", if (cornerRadii != null) 1f else 0f)
            highlight.setFloatUniform("cornerRadii", cornerRadii?.x ?: radius, cornerRadii?.y ?: radius)
            highlight.setFloatUniform("secondaryEnabled", if (secondaryLensBounds != null) 1f else 0f)
            val secondaryHighlight = secondaryLensBounds ?: opticalHighlightBounds
            highlight.setFloatUniform("secondaryCenter", secondaryHighlight.center.x, secondaryHighlight.center.y)
            highlight.setFloatUniform("secondaryHalfSize", secondaryHighlight.width / 2f, secondaryHighlight.height / 2f)
            highlight.setFloatUniform("secondaryRadii", secondaryLensRadii?.x ?: radius, secondaryLensRadii?.y ?: radius)
            highlight.setFloatUniform("smoothing", lensSmoothing)
            bindLiquidMenuField(highlight, menuField)
            highlight.setFloatUniform("opacity", highlightOpacity)
            highlight.setFloatUniform("angle", 0f)
            highlight.setFloatUniform("curvature", .75f)
            highlight.setFloatUniform("height", scope.density)
        }
        // This rectangle anchors the light field; only the moving glass outline clips it.
        val lightBounds = pressHighlightBounds ?: bounds
        val glow = pressHighlight?.takeIf { it.glowProgress > 0f }
        val glowTint = pressTint ?: recipe?.tint
        val glowClear = pressClear ?: ((sourceFilterMaterial ?: materialPreset) == NavigationGlassMaterial.Clear)
        val glowDark = pressIsDark ?: isDark
        if (isRuntimeShaderSupported() && completeNativeMaterial) {
            fun Offset.sampled() = Offset(x * sampleScale.x, y * sampleScale.y)
            fun Size.sampled() = Size(width * sampleScale.x, height * sampleScale.y)
            // Preserve the optical texture barrier: fused menus store A, fallbacks store A+B.
            // Raw L0 remains in a separate region for the native exterior completion branch.
            val base = IntSize(ceil(viewport.width * renderScale).toInt(), ceil(viewport.height * renderScale).toInt())
            val packedOptical = if (fuseTransitionRefraction) refracted else {
                material.clip = true
                material.compositingStrategy = CompositingStrategy.Offscreen
                material.renderEffect = null
                desktopLayers.record(material, this@GlassMorphRenderer.density, recordedLayoutDirection, base) { drawLayer(refracted) }
                material
            }
            val transitionRefraction = if (fuseTransitionRefraction && customOptics) {
                val opticalBounds = lensBounds ?: bounds
                val sampleBounds = Rect(
                    sourceOffset.x + opticalBounds.left * sampleScale.x,
                    sourceOffset.y + opticalBounds.top * sampleScale.y,
                    sourceOffset.x + opticalBounds.right * sampleScale.x,
                    sourceOffset.y + opticalBounds.bottom * sampleScale.y,
                )
                NativeMenuTransitionRefraction(
                    sampleExtent = base,
                    drawingBounds = Rect(
                        (sourceOffset.x + bounds.left * sampleScale.x) * renderScale - 1f,
                        (sourceOffset.y + bounds.top * sampleScale.y) * renderScale - 1f,
                        (sourceOffset.x + bounds.right * sampleScale.x) * renderScale + 1f,
                        (sourceOffset.y + bounds.bottom * sampleScale.y) * renderScale + 1f,
                    ),
                    center = Offset(sampleBounds.center.x * renderScale, sampleBounds.center.y * renderScale),
                    halfSize = Size(sampleBounds.width * renderScale / 2f, sampleBounds.height * renderScale / 2f),
                    height = lensHeight * renderScale, amount = -lensAmount * renderScale,
                    hasSecondary = secondaryLensBounds != null,
                )
            } else null
            // Menus retain source-shadow capability at zero opacity; other transitions keep their endpoint bounds.
            val sourceShadow = if (!decoupleCompleteShadow && sourceRecipe != null && secondaryLensBounds != null &&
                (progress < 1f || menuField != null)) {
                val originalExtent = sourceNativeMaterial.minimumDimension.takeIf { it.isFinite() }
                    ?: secondaryLensBounds.size.minDimension / scope.density
                NativeGlassSourceShadow(navigationNativeShadowProfile(originalExtent, sourceFilterMaterial),
                    Rect((secondaryLensBounds.topLeft - bounds.topLeft).sampled(), secondaryLensBounds.size.sampled()),
                    Offset((secondaryLensRadii?.x ?: radius) * sampleScale.x,
                        (secondaryLensRadii?.y ?: radius) * sampleScale.y), 1f - progress)
            } else null
            val resolvedTargetRecipe = requireNotNull(targetRecipe)
            val completion = NativeGlassCompletion(resolvedTargetRecipe, isDark, clearFraction, darkFraction = opticalDarkFraction,
                materialAlpha = if (sourceRecipe != null) progress else 1f,
                edgeAlpha = innerShadowProgress,
                shadow = if (decoupleCompleteShadow) null else navigationNativeShadowProfile(bounds.size.minDimension / scope.density, materialPreset),
                shadowAlpha = dropShadowAlpha,
                sourceRecipe = sourceRecipe, sourceAlpha = if (sourceRecipe != null) 1f - progress else 0f,
                outputSize = Size(bounds.width * sampleScale.x, bounds.height * sampleScale.y),
                outputDensity = scope.density * minOf(sampleScale.x, sampleScale.y),
                textureScale = renderScale, highlightAlpha = highlightOpacity, sourceShadow = sourceShadow,
                specializeMenuTint = menuField != null, outputAlpha = outputAlpha)
            val outLogical = requireNotNull(completion.outputSize)
            val outDensity = requireNotNull(completion.outputDensity)
            val tintGuard = if (resolvedTargetRecipe.hasTintMatrix() || sourceRecipe?.hasTintMatrix() == true)
                10f * outDensity + 1.5f else 0f
            val shadowRadius = max(completion.shadow?.radius ?: 0f, sourceShadow?.profile?.radius ?: 0f)
            val outGuard = ceil(max(max(.5333333333333333f * outDensity + 1f, tintGuard),
                navigationShadowSupport(shadowRadius, outDensity)))
            val targetOutW = ceil(outLogical.width + outGuard * 2f).toInt()
            val targetOutH = ceil(outLogical.height + outGuard * 2f).toInt()
            val opticalOutput = transitionRefraction?.let {
                // B reads A only inside drawingBounds. Its unit normal and spectral
                // offsets displace each axis by at most twice the lens amount. Keep
                // one extra texel for interpolation, without trimming A's mip inputs.
                val support = it.drawingBounds.inflate(2f * abs(it.amount) + 1f)
                Rect(maxOf(0f, floor(support.left)), maxOf(0f, floor(support.top)),
                    minOf(base.width.toFloat(), ceil(support.right)),
                    minOf(base.height.toFloat(), ceil(support.bottom)))
            } ?: Rect(0f, 0f, base.width.toFloat(), base.height.toFloat())
            val sampleMinX = effectOrigin.x - outGuard * renderScale - 2f
            val sampleMinY = effectOrigin.y - outGuard * renderScale - 2f
            val sampleMaxX = effectOrigin.x + (outLogical.width + outGuard) * renderScale + 2f
            val sampleMaxY = effectOrigin.y + (outLogical.height + outGuard) * renderScale + 2f
            val unionLeft = if (transitionRefraction != null) minOf(sampleMinX, opticalOutput.left) else sampleMinX
            val unionTop = if (transitionRefraction != null) minOf(sampleMinY, opticalOutput.top) else sampleMinY
            val unionRight = if (transitionRefraction != null) maxOf(sampleMaxX, opticalOutput.right) else sampleMaxX
            val unionBottom = if (transitionRefraction != null) maxOf(sampleMaxY, opticalOutput.bottom) else sampleMaxY
            val cropLeft = floor(unionLeft).toInt().coerceIn(0, (base.width - 1).coerceAtLeast(0))
            val cropTop = floor(unionTop).toInt().coerceIn(0, (base.height - 1).coerceAtLeast(0))
            val cropRight = ceil(unionRight).toInt().coerceIn(cropLeft + 1, base.width)
            val cropBottom = ceil(unionBottom).toInt().coerceIn(cropTop + 1, base.height)
            val cropBase = IntSize(cropRight - cropLeft, cropBottom - cropTop)
            val cropOrigin = Offset(cropLeft.toFloat(), cropTop.toFloat())
            val cw = cropBase.width
            val ch = cropBase.height
            val horizOptRect = IntRect(cw + 2, 0, cw * 2 + 2, ch)
            val vertOptRect = IntRect(0, ch + 2, cw, ch * 2 + 2)
            val horizArea = maxOf(horizOptRect.right, targetOutW).toLong() * maxOf(ch, targetOutH)
            val vertArea = maxOf(cw, targetOutW).toLong() * maxOf(vertOptRect.bottom, targetOutH)
            val optRect = if (horizArea <= vertArea) horizOptRect else vertOptRect
            val storageSize = IntSize(maxOf(cw, optRect.right), maxOf(ch, optRect.bottom))
            val shiftedOrigin = effectOrigin - cropOrigin
            val shiftedTransitionRefraction = transitionRefraction?.let {
                it.copy(
                    sampleExtent = cropBase,
                    drawingBounds = it.drawingBounds.translate(-cropOrigin),
                    center = it.center - cropOrigin,
                )
            }
            val completedEffect = if (fuseTransitionRefraction) {
                nativeFilterScope.completeNativeMenuFilteredGlass(cropBase, shiftedOrigin, requireNotNull(filterField),
                    completion, shiftedTransitionRefraction, opticalRect = optRect, storageSize = storageSize,
                    pairedMenu = pairedMenu)
            } else nativeFilterScope.completeNativeFilteredGlass(cropBase, null, isDark,
                materialPreset, 1f, origin = shiftedOrigin, field = filterField, completion = completion,
                filteredIsNativeRaw = true, opticalRect = optRect, storageSize = storageSize)
            val outputOrigin = nativeFilterScope.materialOutputOrigin
            val outputSize = requireNotNull(nativeFilterScope.materialOutputSize)
            val packedSize = IntSize(maxOf(storageSize.width, outputSize.width), maxOf(storageSize.height, outputSize.height))
            val completed = requireNotNull(atlasBacking)
            completed.clip = true
            completed.compositingStrategy = CompositingStrategy.Offscreen
            completed.renderEffect = (if (isRuntimeShaderSupported() && !supportsSkiaBlenders() && glow != null) {
                val sourceBounds = Rect(outputOrigin + (lightBounds.topLeft - bounds.topLeft).sampled(),
                    lightBounds.size.sampled())
                ImageFilter.makeCompose(pressLight.effect(glow.glowProgress,
                    sourceBounds.topLeft + Offset(sourceBounds.width * glow.position.x, sourceBounds.height * glow.position.y),
                    sourceBounds, scope.density * minOf(sampleScale.x, sampleScale.y), glowDark, glowTint, glowClear,
                    glow.dissipationProgress), completedEffect)
            } else completedEffect).asComposeRenderEffect()
            // This private packing layer records two live RenderNode references. Its effect and
            // both source layers still update independently when their content or uniforms change.
            val recording = if (isRenderEffectSupported()) PackedMaterialRecording(
                completed, packedOptical, cropBase, packedSize, opticalOutput, cropOrigin, optRect, menuInset,
                this@GlassMorphRenderer.density.density, this@GlassMorphRenderer.density.fontScale, recordedLayoutDirection,
            ) else null
            if (recording == null || recording != packedMaterialRecording) {
                val finalInputSize = if (recording != null && supportsSkiaBlenders()) {
                    completedBacking.resolve(packedSize, alignTo64 = true, inset = menuInset)
                } else packedSize
                desktopLayers.record(completed, this@GlassMorphRenderer.density, recordedLayoutDirection, finalInputSize) {
                    clipRect(0f, 0f, cw.toFloat(), ch.toFloat()) {
                        withTransform({ translate(-cropOrigin.x, -cropOrigin.y) }) {
                            drawLayer(source)
                        }
                    }
                    withTransform({ translate(optRect.left.toFloat(), optRect.top.toFloat()) }) {
                        val localClip = opticalOutput.translate(-cropOrigin)
                        val l = maxOf(0f, localClip.left)
                        val t = maxOf(0f, localClip.top)
                        val r = minOf(cw.toFloat(), localClip.right)
                        val b = minOf(ch.toFloat(), localClip.bottom)
                        if (r > l && b > t) {
                            clipRect(l, t, r, b) {
                                withTransform({ translate(-cropOrigin.x - menuInset, -cropOrigin.y - menuInset) }) {
                                    drawLayer(packedOptical)
                                }
                            }
                        }
                    }
                }
                packedMaterialRecording = recording
            } else desktopLayers.bind(completed, completed.size)
            withTransform({
                translate(bounds.left - outputOrigin.x / sampleScale.x, bounds.top - outputOrigin.y / sampleScale.y)
                scale(1f / sampleScale.x, 1f / sampleScale.y, Offset.Zero)
            }) {
                clipRect(0f, 0f, packedSize.width.toFloat(), packedSize.height.toFloat()) {
                    translate(-menuInset.toFloat(), -menuInset.toFloat()) { drawLayer(completed) }
                }
            }
            if (supportsSkiaBlenders() && glow != null) {
                clipGlassShape(bounds, radius, shape, path) {
                    inset(bounds.left, bounds.top, size.width - bounds.right, size.height - bounds.bottom) {
                        val sourceBounds = lightBounds.translate(-bounds.topLeft)
                        pressLight.draw(this, glow.glowProgress,
                            sourceBounds.topLeft + Offset(sourceBounds.width * glow.position.x, sourceBounds.height * glow.position.y),
                            sourceBounds = sourceBounds, clampPosition = pressHighlightBounds == null,
                            isDark = glowDark, tint = glowTint, clear = glowClear, dissipationProgress = glow.dissipationProgress)
                    }
                }
            }
            return@with
        }
        val useNavigationMaterial = nativeBackgroundFilter
        var materialOrigin = Offset.Zero
        if (useNavigationMaterial) {
            val nativeSize = size
            // The material has no filter of its own. Its guarded source/effect layers
            // keep the full optical capture; only the final compositing target is cropped.
            // Integer texel origins preserve the original raster and bilinear sample grid.
            materialOrigin = Offset(
                floor((sourceOffset.x + bounds.left) * renderScale) - 1f,
                floor((sourceOffset.y + bounds.top) * renderScale) - 1f,
            )
            // Reserve the stable endpoint host on the first frame, avoiding repeated
            // allocations while the opening droplet grows through the size buckets.
            val requiredWidth = maxOf(
                (ceil((sourceOffset.x + bounds.right) * renderScale) + 1f - materialOrigin.x).toInt(),
                ceil(nativeSize.width * renderScale).toInt() + 3,
            )
            val requiredHeight = maxOf(
                (ceil((sourceOffset.y + bounds.bottom) * renderScale) + 1f - materialOrigin.y).toInt(),
                ceil(nativeSize.height * renderScale).toInt() + 3,
            )
            materialWidth = maxOf(materialWidth, (requiredWidth + 63) / 64 * 64)
            materialHeight = maxOf(materialHeight, (requiredHeight + 63) / 64 * 64)
            val bufferSize = IntSize(materialWidth, materialHeight)
            material.clip = true
            material.compositingStrategy = CompositingStrategy.Offscreen
            desktopLayers.record(material,
                density = this@GlassMorphRenderer.density,
                layoutDirection = recordedLayoutDirection,
                size = bufferSize,
            ) {
                // Material pixels map to (local + sourceOffset) * renderScale - origin.
                withTransform({
                    translate(-materialOrigin.x, -materialOrigin.y)
                    scale(renderScale, renderScale, Offset.Zero)
                    translate(sourceOffset.x, sourceOffset.y)
                }) {
                    val previousSize = drawContext.size
                    drawContext.size = nativeSize
                    try {
                        withTransform({
                            scale(1f / sampleScale.x, 1f / sampleScale.y, Offset.Zero)
                            translate(-sourceOffset.x, -sourceOffset.y)
                            scale(1f / renderScale, 1f / renderScale, Offset.Zero)
                        }) { drawLayer(refracted) }
                        inset(bounds.left, bounds.top, size.width - bounds.right, size.height - bounds.bottom) {
                            if (materialPaint != null) materialPaint()
                            else if (recipe == null) drawNavigationGlassMaterial(tint, isDark, tintMultiplier, materialPreset, materialTint)
                        }
                        if (recipe != null) {
                            innerShadows.drawMaterial(this, shape, recipe, bounds, isDark, alpha = innerShadowProgress,
                                field = edgeField, clearFraction = clearFraction)
                        } else innerShadows.drawEdges(this, shape, bounds, isDark, alpha = innerShadowProgress,
                            field = edgeField, clearFraction = clearFraction)
                    } finally {
                        drawContext.size = previousSize
                    }
                }
            }
            material.renderEffect = if (isRuntimeShaderSupported() && !supportsSkiaBlenders() && glow != null) {
                val sourceBounds = Rect(
                    (lightBounds.topLeft + sourceOffset) * renderScale - materialOrigin,
                    lightBounds.size * renderScale,
                )
                pressLight.effect(
                    glow.glowProgress,
                    sourceBounds.topLeft + Offset(sourceBounds.width * glow.position.x, sourceBounds.height * glow.position.y),
                    sourceBounds, scope.density * renderScale, glowDark, glowTint, glowClear,
                    glow.dissipationProgress,
                ).asComposeRenderEffect()
            } else null
        } else {
            clipGlassShape(bounds, radius, shape, path) {
                if (appearance.usesBackdrop) {
                    withTransform({
                        scale(1f / sampleScale.x, 1f / sampleScale.y, Offset.Zero)
                        translate(-sourceOffset.x, -sourceOffset.y)
                        scale(1f / renderScale, 1f / renderScale, Offset.Zero)
                    }) { drawLayer(refracted) }
                }
                if (materialPaint != null) {
                    inset(bounds.left, bounds.top, size.width - bounds.right, size.height - bounds.bottom) {
                        materialPaint()
                    }
                } else {
                    drawRect(
                        tint.copy(
                            alpha = if (appearance.reduceTransparency) 1f
                                else (tint.alpha * tintMultiplier).coerceIn(0f, 1f),
                        ),
                        topLeft = bounds.topLeft,
                        size = bounds.size,
                    )
                }
            }
        }
        clipGlassShape(bounds, radius, shape, path) {
            if (useNavigationMaterial) {
                withTransform({
                    translate(
                        materialOrigin.x / renderScale - sourceOffset.x,
                        materialOrigin.y / renderScale - sourceOffset.y,
                    )
                    scale(1f / renderScale, 1f / renderScale, Offset.Zero)
                }) { drawLayer(material) }
            }
            if (supportsSkiaBlenders() && highlightOpacity > 0f) {
                val canvas = drawContext.canvas.nativeCanvas
                val blender = highlightBlender
                if (blender != null) {
                    blender.prepareHighlight(clearFraction)
                    highlightPaint.shader = highlight?.snapshot()
                    highlightPaint.blender = blender.shader.snapshot()
                    canvas.drawPath(path.asSkiaPath(), highlightPaint)
                }
            }
            if (supportsSkiaBlenders() && glow != null) {
                inset(bounds.left, bounds.top, size.width - bounds.right, size.height - bounds.bottom) {
                    val source = lightBounds.translate(-bounds.topLeft)
                    pressLight.draw(
                        this,
                        glow.glowProgress,
                        source.topLeft + Offset(
                            source.width * glow.position.x,
                            source.height * glow.position.y,
                        ),
                        sourceBounds = source,
                        clampPosition = pressHighlightBounds == null,
                        isDark = glowDark,
                        tint = glowTint,
                        clear = glowClear,
                        dissipationProgress = glow.dissipationProgress,
                    )
                }
            }
        }
    }
}

/** Reuse the standard native material graph over a morph's viewport-coordinate source. */
private class MorphNativeFilterScope : BackdropEffectScopeImpl() {
    override var supportsRetainedOpticalStage: Boolean = false
    override val supportsNativeGlassHardwareLinearSampling: Boolean get() = true
    override var shape: Shape = RectangleShape

    fun configure(scope: DrawScope, shape: Shape, size: Size, density: Float) {
        this.shape = shape
        this.size = size
        this.density = density
        fontScale = scope.fontScale
        layoutDirection = scope.layoutDirection
    }
}

/**
 * Remember outside the animation branch; only attach while a home control morphs.
 * Shaders/layers survive endpoints and the normal material resumes at rest.
 * The capture band covers both width endpoints and the mini-player's vertical travel.
 * Content and hit targets retain their original layout and gesture modifiers.
 */
@Composable
fun rememberMorphingNavigationGlass(
    backdrop: Backdrop,
    active: Boolean,
    shape: Shape,
    tint: Color,
    navigationMaterial: Boolean,
    pressProgress: () -> Float,
    layerBlock: GraphicsLayerScope.() -> Unit,
    isDark: Boolean = false,
    tintMultiplier: Float = 1.25f,
    lensSource: Boolean = false,
    captureWidth: Dp? = null,
    verticalTravel: Dp = 0.dp,
    morphProgress: () -> Float = { 0f },
    backdropPosition: (() -> Offset)? = null,
    material: NavigationGlassMaterial? = null,
    materialTint: Color? = null,
    refractionHeight: Dp = Dp.Unspecified,
    refractionAmount: Dp = Dp.Unspecified,
    frostRadius: Dp? = null,
    darkFraction: Float = if (isDark) 1f else 0f,
): Modifier {
    val surfaceMaterial = material.takeUnless { lensSource }
    val surfaceFrost = if (lensSource) 8.dp else frostRadius ?: surfaceMaterial?.frostRadius ?: 5.dp
    val renderer = rememberGlassMorphRenderer(
        backdrop, active, surfaceFrost,
        materialPreset = surfaceMaterial, isDark = isDark, darkFraction = darkFraction,
    )
    val view = LocalWindowInfo.current
    if (!active) return Modifier
    val recording = remember(renderer, view.containerSize.width, view.containerSize.height) { MorphCaptureBand() }
    return Modifier.graphicsLayer(layerBlock)
        .onGloballyPositioned { recording.coordinates = it }
        .drawWithContent {
            val coordinates = recording.coordinates
            if (coordinates != null && coordinates.isAttached) {
                // Local backdrop layers can move inside a fixed capture band. Refresh
                // their recorded translation without replacing the buffers or shaders.
                val sourcePosition = backdropPosition?.invoke()
                if (recording.sourcePosition != sourcePosition) {
                    renderer.invalidateRecording()
                    recording.sourcePosition = sourcePosition
                }
                val origin = coordinates.positionInRoot()
                val visualEnd = coordinates.localToRoot(Offset(size.width, size.height))
                val sampleScale = Offset(
                    ((visualEnd.x - origin.x) / size.width.coerceAtLeast(1f)).coerceAtLeast(0.001f),
                    ((visualEnd.y - origin.y) / size.height.coerceAtLeast(1f)).coerceAtLeast(0.001f),
                )
                val opticalScale = maxOf(1f, sampleScale.x, sampleScale.y)
                val profile = navigationGlassGeometryProfile(size.minDimension / density, surfaceMaterial)
                val fillRatio = if (surfaceMaterial == NavigationGlassMaterial.Clear) 1f else 8f / 5f
                val mipLod = nativeNavigationGlassLod(surfaceFrost.toPx() * opticalScale * DefaultGlassRenderScale * fillRatio)
                val mipSupport = navigationGlassMipSupport(mipLod) / DefaultGlassRenderScale
                val customOptics = lensSource || refractionHeight.value.isFinite() || refractionAmount.value.isFinite()
                val raySupport = if (customOptics) {
                    val amount = if (lensSource) 28.dp.toPx()
                        else refractionAmount.value.takeIf { it.isFinite() }?.let { abs(refractionAmount.toPx()) }
                            ?: profile.innerAmount * density
                    2f * amount * opticalScale
                } else profile.outerAmount * density * opticalScale
                // Explicit sourceSize bypasses the filter's default padding calculation.
                // Keep its complete discrete mip stencil and optical rays in this capture.
                val capturePadding = maxOf(16.dp.toPx(), mipSupport + raySupport)
                val initialTop = origin.y - verticalTravel.toPx() * morphProgress().coerceIn(0f, 1f)
                val captureRight = if (captureWidth != null) origin.x + size.width + capturePadding
                    else view.containerSize.width.toFloat().coerceAtLeast(size.width)
                val cachedViewport = recording.viewport
                // IME movement can carry a control beyond its normal morph path.
                // Keep reusing the capture until that extra travel leaves its band.
                val viewport = if (cachedViewport == null ||
                    origin.y - capturePadding < cachedViewport.top ||
                    origin.y + size.height + capturePadding > cachedViewport.bottom
                ) {
                    Rect(
                        left = if (captureWidth != null) captureRight - captureWidth.toPx() - capturePadding * 2f else 0f,
                        top = initialTop - capturePadding,
                        right = captureRight,
                        bottom = initialTop + maxOf(size.height, 64.dp.toPx()) + verticalTravel.toPx() + capturePadding,
                    ).also { recording.viewport = it }
                } else cachedViewport
                val press = pressProgress()
                renderer.draw(
                    scope = this,
                    coordinates = coordinates,
                    viewport = viewport,
                    origin = origin,
                    bounds = Rect(Offset.Zero, size),
                    radius = size.minDimension / 2f,
                    shape = shape,
                    tint = tint,
                    highlightAlpha = if (lensSource) press else 1f,
                    tintMultiplier = tintMultiplier,
                    refractionHeight = if (lensSource) 24.dp * press else refractionHeight,
                    refractionAmount = if (lensSource) 28.dp * press else refractionAmount,
                    navigationOutline = !lensSource,
                    navigationMaterial = navigationMaterial,
                    dropShadowAlpha = if (lensSource) 0f else 1f,
                    isDark = isDark,
                    sampleScale = sampleScale,
                    materialTint = materialTint,
                )
            }
            drawContent()
        }
        // Match drawBackdrop's descendant clip. The renderer's exterior shadow stays outside it.
        .clip(SkiaConvexShape(shape))
}

private class MorphCaptureBand {
    var coordinates: LayoutCoordinates? = null
    var viewport: Rect? = null
    var sourcePosition: Offset? = null
}

// Shared native continuous field in a fixed viewport; the outline clips its final coverage.
const val LiquidMorphFieldShader = NativeGlassSdfFunctions + """
uniform shader smoothedField;
uniform float smoothedFieldEnabled;
uniform float2 fieldCoordinateScale;
uniform float2 fieldCoordinateOffset;
uniform float fieldDistanceScale;
uniform float2 fieldGradientScale;
uniform float2 fieldExtent;
// QuartzCore supercircle_sdf_sampler (24A434, 0x1c39c8dd0).
float3 liquidAnalyticFieldGradient(float2 point, float normalMix) {
    float3 a = float3(0.0);
    float3 b = float3(0.0);
    bool anchorOnly = normalMix < -0.5;
    // Keep one supercircle SDF call site for both lobes and anchor fallback.
    for (int lobe = 0; lobe < 2; ++lobe) {
        int idx = anchorOnly ? 1 : lobe;
        float2 c = idx == 0 ? center : secondaryCenter;
        float2 hs = idx == 0 ? halfSize : secondaryHalfSize;
        float2 cr = idx == 0 ? cornerRadii : secondaryRadii;
        float3 f = nativeGlassRoundedField(point - c, hs, cr, anchorOnly ? 0.0 : normalMix);
        if (anchorOnly) return f;
        if (lobe == 0) {
            a = f;
            if (secondaryEnabled < 0.5) return a;
        } else {
            b = f;
        }
    }
    // QuartzCore SDFUnion, iOS 24A434, 0x1c39e27d0: only opposing
    // unit gradients widen the polynomial union between the two skins.
    float k = smoothing * clamp(0.5 - 0.5 * dot(a.yz, b.yz), 0.0, 1.0);
    if (k <= 0.000001) return a.x < b.x ? a : b;
    float h = clamp(0.5 + 0.5 * (a.x - b.x) / k, 0.0, 1.0);
    return float3(mix(a.x, b.x, h) - k * h * (1.0 - h), mix(a.yz, b.yz, h));
}
float3 liquidAnalyticFieldGradient(float2 point) {
    return liquidAnalyticFieldGradient(point, 0.5);
}
float3 liquidFieldGradient(float2 point, float normalMix) {
    if (smoothedFieldEnabled > 0.5) {
        float2 pixel = point * fieldCoordinateScale + fieldCoordinateOffset;
        // The Gaussian grid covers a narrow skin band. Clamping its exterior distance
        // would extend the native key strip across the remaining consumer rectangle.
        if (pixel.x >= 0.5 && pixel.y >= 0.5 &&
            pixel.x <= fieldExtent.x - 0.5 && pixel.y <= fieldExtent.y - 0.5) {
            float3 field = smoothedField.eval(pixel).rgb;
            return field * float3(fieldDistanceScale, fieldGradientScale);
        }
    }
    return liquidAnalyticFieldGradient(point, normalMix);
}
float3 liquidFieldGradient(float2 point) {
    return liquidFieldGradient(point, 0.5);
}

"""

private const val MorphGlassFieldShader = """
uniform float2 nativeFieldOrigin;
uniform float shapeNormalMix;
uniform float anchorOpticsMix;
uniform float2 center;
uniform float2 halfSize;
uniform float2 cornerRadii;
uniform float secondaryEnabled;
uniform float2 secondaryCenter;
uniform float2 secondaryHalfSize;
uniform float2 secondaryRadii;
uniform float smoothing;
$LiquidMorphFieldShader
float3 navigationGlassField(float2 point) {
    float2 p = point + nativeFieldOrigin;
    float3 anchor = float3(0.0);
    if (anchorOpticsMix > 0.0) anchor = liquidAnalyticFieldGradient(p, -1.0);
    if (anchorOpticsMix >= 1.0) return anchor;
    float3 contour = liquidFieldGradient(p, shapeNormalMix);
    if (anchorOpticsMix <= 0.0) return contour;
    return mix(contour, anchor, anchorOpticsMix);
}
float navigationGlassShadowDistance(float2 point) { return liquidAnalyticFieldGradient(point + nativeFieldOrigin).x; }
"""

/** A contour's conservative capture bounds are not its physical shadow silhouette. */

private fun nativeMorphShadowField(shape: Shape): NativeGlassFilterField? {
    val contour = shape as? LiquidMenuContour ?: return null
    return NativeGlassFilterField(MorphGlassFieldShader) { shader ->
        val primary = contour.incoming
        val secondary = contour.outgoing ?: primary
        shader.setFloatUniform("nativeFieldOrigin", 0f, 0f)
        shader.setFloatUniform("shapeNormalMix", .5f)
        shader.setFloatUniform("center", primary.center.x, primary.center.y)
        shader.setFloatUniform("halfSize", primary.width * .5f, primary.height * .5f)
        shader.setFloatUniform("cornerRadii", contour.incomingRadii.x, contour.incomingRadii.y)
        shader.setFloatUniform("secondaryEnabled", if (contour.outgoing == null) 0f else 1f)
        shader.setFloatUniform("secondaryCenter", secondary.center.x, secondary.center.y)
        shader.setFloatUniform("secondaryHalfSize", secondary.width * .5f, secondary.height * .5f)
        shader.setFloatUniform("secondaryRadii", contour.outgoingRadii.x, contour.outgoingRadii.y)
        shader.setFloatUniform("smoothing", contour.smoothing)
        // Exterior shadows need an unbounded distance field beyond the skin's sampled band.
        bindLiquidMenuField(shader, null)
    }
}

private const val TransitionRefractionShader = NativeGlassRefractionFunctions + """
uniform shader content;
uniform float2 sampleExtent;
uniform float4 drawingBounds;
uniform float2 center;
uniform float2 halfSize;
uniform float radius;
uniform float2 cornerRadii;
uniform float ellipticalCorners;
uniform float secondaryEnabled;
uniform float2 secondaryCenter;
uniform float2 secondaryHalfSize;
uniform float2 secondaryRadii;
uniform float smoothing;
uniform float height;
uniform float amount;
uniform float outerHeight;
uniform float outerAmount;
uniform float refractionOpacity;
uniform float refractionEdgeWidth;
uniform float chromatic;

float2 safeNormal(float2 v) { return v / max(length(v), 0.0001); }

$LiquidMorphFieldShader

half4 sampleContent(float2 coord) {
    return content.eval(clamp(coord, float2(0.5), sampleExtent - float2(0.5)));
}
half4 nativeGlassSample(float2 coord, float blurRadius) { return sampleContent(coord); }
""" + NativeGlassSpectralFunctions + CustomGlassChromaticFunctions + """

half4 main(float2 coord) {
    if (ellipticalCorners > 0.5 && (coord.x < drawingBounds.x || coord.y < drawingBounds.y ||
        coord.x > drawingBounds.z || coord.y > drawingBounds.w)) return half4(0.0);
    if (height <= 0.0 || amount == 0.0) return sampleContent(coord);
    float2 p = coord - center;
    float3 liquid = nativeGlassRoundedField(p, halfSize, float2(radius), 0.5);
    if (ellipticalCorners > 0.5) {
        liquid = liquidFieldGradient(coord);
    }
    float sd = liquid.x;
    if (secondaryEnabled < 0.5 && (abs(p.x) > halfSize.x + 1.0 || abs(p.y) > halfSize.y + 1.0)) return half4(0.0);
    if (-sd >= max(height, outerHeight)) return sampleContent(coord);
    float d = nativeGlassDisplacement(sd, 1.0 / height, amount);
    float2 grad = liquid.yz;
    float2 refracted = coord + d * grad;
    half4 result = sampleContent(refracted);
    if (chromatic > 0.5) result = nativeGlassAberrate(refracted,
        customGlassChromaticVector(d * grad, p, halfSize), 0.0);
    if (outerHeight > 0.0 && outerAmount != 0.0 && refractionOpacity > 0.0) {
        float outerDistance = nativeGlassDisplacement(sd, 1.0 / outerHeight, outerAmount);
        half4 outer = sampleContent(coord + outerDistance * grad);
        result = mix(result, outer, half(nativeGlassRefractionWeight(sd, -refractionEdgeWidth, 0.0, refractionOpacity)));
    }
    return result;
}
"""

// The same native CASDF strip used by live surfaces, evaluated on the retained contour.
private const val TransitionHighlightShader = """
uniform float2 center;
uniform float2 halfSize;
uniform float radius;
uniform float2 cornerRadii;
uniform float ellipticalCorners;
uniform float secondaryEnabled;
uniform float2 secondaryCenter;
uniform float2 secondaryHalfSize;
uniform float2 secondaryRadii;
uniform float smoothing;
uniform float opacity;
uniform float angle;
uniform float curvature;
uniform float height;
$LiquidMorphFieldShader
""" + NativeGlassEdgeFunctions + NativeCasdfHighlightMaskFunctions + """
half4 main(float2 coord) {
    float3 field = ellipticalCorners > .5 ? liquidFieldGradient(coord)
        : nativeGlassRoundedField(coord - center, halfSize, float2(radius), 0.0);
    float mask = nativeCasdfHighlightCoverage(field.x, field.yz, height, angle, curvature) * opacity;
    return half4(0.0, 0.0, 0.0, mask);
}
"""
