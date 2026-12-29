// Desktop adaptation: Compose for JVM; Android implementation remains in src/main.
package io.github.neoruaa.glasmio.icons

import androidx.annotation.RestrictTo
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontFeature
import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.TextLine
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.shaper.ShapingOptions
import kotlin.math.roundToInt

/** Code points are resolved by the SF Symbols CLI using exact-name matching. */
@Immutable
enum class SfSymbol(
    val systemName: String,
    val codePoint: Int,
    val autoMirrored: Boolean = false,
) {
    // Catalog-only symbols: not public font code points.
    PrivateHome("private:home", -1),
    PrivateHomeFilled("private:home.fill", -1),
    House("house", 0x10039E),
    HouseFilled("house.fill", 0x10039F),
    MusicHouse("music.house", 0x1004BC),
    MusicHouseFilled("music.house.fill", 0x1004BD),
    SquareStack("square.stack", 0x10040B),
    SquareStackFilled("square.stack.fill", 0x10040C),
    Layers("square.3.layers.3d", 0x100BF0),
    InfoCircle("info.circle", 0x100174),
    Sparkles("sparkles", 0x1001BF),
    MusicNote("music.note", 0x10046A),
    MusicNoteSquareStackFilled("music.note.square.stack.fill", 0x10343A),
    RadioWaves("dot.radiowaves.left.and.right", 0x100319),
    RadioFilled("radio.fill", 0x100A95),
    Safari("safari", 0x1003AC),
    SafariFilled("safari.fill", 0x1003AD),
    MusicNoteList("music.note.list", 0x10046C),
    Microphone("mic", 0x1002B0),
    Heart("heart", 0x1002B4),
    Star("star", 0x1002C2),
    StarFilled("star.fill", 0x1002C3),
    Download("arrow.down.circle", 0x100078),
    DownloadFilled("arrow.down.circle.fill", 0x100079),
    Cloud("icloud", 0x10030B),
    CloudFilled("icloud.fill", 0x10030C),
    Clock("clock", 0x10042B),
    ClockFilled("clock.fill", 0x10042C),
    ArrowClockwise("arrow.clockwise", 0x100148),
    Warning("exclamationmark.triangle", 0x1001FE),
    Search("magnifyingglass", 0x1002AB),
    Settings("gear", 0x10035F),
    Gearshape("gearshape", 0x1008CB),
    PersonFilled("person.fill", 0x10026A),
    Waveform("waveform", 0x10066B),
    PlayFilled("play.fill", 0x100284),
    PauseFilled("pause.fill", 0x100286),
    ForwardFilled("forward.fill", 0x10028C),
    BackwardFilled("backward.fill", 0x10028A),
    Ellipsis("ellipsis", 0x100360),
    Close("xmark", 0x100184),
    ChevronBack("chevron.left", 0x100189, autoMirrored = true),
}

val LocalSfToolbarSymbols = staticCompositionLocalOf { false }

/** Inherits an animated weight for symbols without an explicit weight. */
@get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
val LocalSfIconVariableWeight = compositionLocalOf<Float?> { null }

@get:RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
val LocalOptionTrailingIconInset = staticCompositionLocalOf { 0.dp }

/**
 * Renders an SF symbol with [size] as its layout slot and [fontSize] as its typographic size.
 * [inkHeight] normalizes measured glyph height before optional slot fitting.
 * Disable [fitGlyphToBounds] to preserve native glyph metrics, including ink outside the slot.
 * Toolbar symbols skip slot fitting; vector fallbacks use the layout slot.
 */
@Composable
fun SfIcon(
    symbol: SfSymbol,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalGlasmioIconTint.current(),
    size: Dp = 24.dp,
    fontSize: TextUnit = TextUnit.Unspecified,
    weight: FontWeight? = null,
    mirrored: Boolean = false,
    fontFeatureSettings: String = "'ss16' 1",
    fitGlyphToBounds: Boolean = true,
    inkHeight: Dp? = null,
) {
    SfIconContent(
        symbol.systemName, symbol.codePoint.takeIf { it >= 0 }, contentDescription,
        Modifier.offset(x = -LocalOptionTrailingIconInset.current).then(modifier), tint, size, fontSize,
        weight, mirrored && symbol.autoMirrored, fontFeatureSettings, fitGlyphToBounds, inkHeight,
    )
}

/** String-name overload of [SfIcon], with the same layout and glyph-fitting behavior. */
@Composable
fun SfIcon(
    systemName: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalGlasmioIconTint.current(),
    size: Dp = 24.dp,
    fontSize: TextUnit = TextUnit.Unspecified,
    weight: FontWeight? = null,
    mirrored: Boolean = false,
    fontFeatureSettings: String = "'ss16' 1",
    fitGlyphToBounds: Boolean = true,
    inkHeight: Dp? = null,
) {
    val fontCodePoint = LocalGlasmioSymbolTypeface.current?.let { SfSymbolCatalog.codePointOrNull(systemName) }
    SfIconContent(
        systemName, fontCodePoint, contentDescription,
        Modifier.offset(x = -LocalOptionTrailingIconInset.current).then(modifier), tint, size,
        fontSize, weight, mirrored, fontFeatureSettings, fitGlyphToBounds, inkHeight,
    )
}

/** Draws the selection mark with its visible stroke at the start of the icon slot. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@Composable
fun SfLeadingCheckmark(size: Dp, weight: FontWeight, tint: Color, modifier: Modifier = Modifier) {
    SfIconContent(
        systemName = "checkmark",
        codePoint = SfSymbolCatalog.codePointOrNull("checkmark"),
        contentDescription = null,
        modifier = modifier,
        tint = tint,
        size = size,
        fontSize = TextUnit.Unspecified,
        weight = weight,
        mirrored = false,
        features = "'ss16' 1",
        fitGlyphToBounds = true,
        inkHeight = null,
        alignInkToStart = true,
    )
}

internal fun DrawScope.symbolInkCenterX(inkWidth: Float, alignInkToStart: Boolean): Float = when {
    !alignInkToStart -> center.x
    layoutDirection == LayoutDirection.Ltr -> inkWidth / 2f
    else -> size.width - inkWidth / 2f
}

private fun resolveSymbolFontSize(size: Dp, fontSize: TextUnit, toolbar: Boolean): TextUnit {
    if (!fontSize.isUnspecified) return fontSize
    // UIKit's navigation bar uses Body (17 pt), Medium, Large in its standard icon slot.
    // Scale the point size together with intentionally smaller/larger layout slots.
    return (size.value * if (toolbar) 17f / 24f else 1f).sp
}

@Composable
private fun SfIconContent(
    systemName: String,
    codePoint: Int?,
    contentDescription: String?,
    modifier: Modifier,
    tint: Color,
    size: Dp,
    fontSize: TextUnit,
    weight: FontWeight?,
    mirrored: Boolean,
    features: String,
    fitGlyphToBounds: Boolean,
    inkHeight: Dp?,
    alignInkToStart: Boolean = false,
) {
    val opticalFeatures = sfComposeOpticalFeatures(features)
    val toolbar = LocalSfToolbarSymbols.current
    val mirrorInLayout = mirrored && LocalLayoutDirection.current == LayoutDirection.Rtl
    val variableWeight = if (weight == null) LocalSfIconVariableWeight.current else null
    val iconWeight = weight ?: variableWeight?.let { FontWeight(it.roundToInt()) }
        ?: if (toolbar) FontWeight.Medium else FontWeight.Normal
    val density = LocalDensity.current
    val requestedSize = with(density) { resolveSymbolFontSize(size, fontSize, toolbar).toPx() }
    val slotSize = with(density) { size.toPx() }
    val requestedInkHeight = with(density) { inkHeight?.toPx() }
    val fitToSlot = fitGlyphToBounds && !toolbar
    val resolved = rememberPackedSfComposeGlyph(systemName, iconWeight, opticalFeatures)
    val packed = (resolved as? PackedGlyphResolution.Ready)?.glyph
    if (packed != null) {
        val bounds = packed.bounds
        val emSize = requestedInkHeight?.takeIf { it.isFinite() && it > 0f }
            ?.let { it * packed.upm / bounds.height } ?: requestedSize
        val naturalScale = emSize / packed.upm
        val scale = if (fitToSlot) minOf(naturalScale, slotSize * .88f / maxOf(bounds.width, bounds.height))
            else naturalScale
        Canvas(modifier.size(size).clearAndSetSemantics {
            if (contentDescription != null) this.contentDescription = contentDescription
        }.then(if (mirrorInLayout) Modifier.scale(-1f, 1f) else Modifier)) {
            val x = symbolInkCenterX(bounds.width * scale, alignInkToStart)
            val y = center.y
            val isolate = packed.layers.any { it.clears || it.opacity < 1f } || tint.alpha < 1f
            if (isolate) drawContext.canvas.saveLayer(Rect(0f, 0f, this.size.width, this.size.height),
                Paint().apply { alpha = tint.alpha })
            try {
                withTransform({
                    translate(x - bounds.center.x * scale, y - bounds.center.y * scale)
                    scale(scale, scale, androidx.compose.ui.geometry.Offset.Zero)
                }) {
                    for (layer in packed.layers) {
                        if (layer.clears) drawPath(layer.path, Color.White, blendMode = BlendMode.DstOut)
                        if (layer.opacity > 0f) drawPath(layer.path, tint.copy(alpha = layer.opacity))
                    }
                }
            } finally {
                if (isolate) drawContext.canvas.restore()
            }
        }
        return
    }
    // Keep the slot stable without showing a different glyph during an IO cache
    // miss. In particular the Material resolver's default Widgets is not a pin,
    // repeat control or lyrics icon. Missing private symbols never fall back.
    if (resolved === PackedGlyphResolution.Loading || systemName.startsWith("private:")) {
        Box(modifier.size(size).clearAndSetSemantics {
            if (contentDescription != null) this.contentDescription = contentDescription
        })
        return
    }
    val baseTypeface = LocalGlasmioSymbolTypeface.current
    val outline = remember(baseTypeface, codePoint, iconWeight, requestedSize, opticalFeatures) {
        if (baseTypeface == null || codePoint == null) null
        else symbolOutline(baseTypeface, codePoint, iconWeight.weight, requestedSize, opticalFeatures)
    }
    if (outline == null) {
        val resolver = LocalGlasmioIconResolver.current
        val candidate = resolver.resolve(systemName)
        val vector = candidate ?: MaterialGlasmioIconResolver.resolve(systemName)
        // A host may explicitly choose Widgets, but the generic library
        // placeholder is not a semantic substitute for an unknown icon.
        if (vector === Icons.Default.Widgets &&
            (resolver === MaterialGlasmioIconResolver || candidate == null)
        ) {
            Box(modifier.size(size).clearAndSetSemantics {
                if (contentDescription != null) this.contentDescription = contentDescription
            })
        } else {
            GlasmioResolvedIcon(vector, contentDescription, modifier, tint, size, mirrorInLayout, alignInkToStart)
        }
        return
    }
    val bounds = outline.getBounds()
    val naturalScale = requestedInkHeight?.takeIf { it.isFinite() && it > 0f }?.div(bounds.height) ?: 1f
    val scale = if (fitToSlot) minOf(naturalScale, slotSize * 0.88f / maxOf(bounds.width, bounds.height))
        else naturalScale
    val iconModifier = modifier.size(size).clearAndSetSemantics {
        if (contentDescription != null) this.contentDescription = contentDescription
    }.then(if (mirrorInLayout) Modifier.scale(-1f, 1f) else Modifier)
    Canvas(iconModifier) {
        val x = symbolInkCenterX(bounds.width * scale, alignInkToStart)
        withTransform({
            translate(x - bounds.center.x * scale, center.y - bounds.center.y * scale)
            scale(scale, scale, androidx.compose.ui.geometry.Offset.Zero)
        }) { drawPath(outline, tint) }
    }
}

/**
 * Shape one covered scalar with the caller's font. Never let system fallback
 * turn a missing private-use glyph into tofu. The copied outline remains valid
 * after the transient Skia font, line and variation clone have been closed.
 */
internal fun symbolOutline(
    typeface: Typeface,
    codePoint: Int,
    weight: Int,
    size: Float,
    features: String,
): Path? {
    if (!Character.isValidCodePoint(codePoint) || !size.isFinite() || size <= 0f ||
        typeface.getUTF32Glyph(codePoint).toInt() == 0
    ) return null
    val axis = typeface.variationAxes?.firstOrNull { it.tag == "wght" }
    val varied = axis?.let {
        typeface.makeClone(FontVariation("wght", weight.toFloat().coerceIn(it.minValue, it.maxValue)))
    }
    try {
        Font(varied ?: typeface, size).use { font ->
            val options = try {
                ShapingOptions.DEFAULT.withFeatures(FontFeature.parseW3(features))
            } catch (_: IllegalArgumentException) {
                ShapingOptions.DEFAULT
            }
            val code = String(Character.toChars(codePoint))
            val glyph = TextLine.make(code, font, options).use { it.glyphs.singleOrNull() } ?: return null
            if (glyph.toInt() == 0) return null
            val path = font.getPath(glyph)?.asComposePath() ?: return null
            return path.takeUnless { it.getBounds().isEmpty }
        }
    } finally {
        if (varied !== typeface) varied?.close()
    }
}
