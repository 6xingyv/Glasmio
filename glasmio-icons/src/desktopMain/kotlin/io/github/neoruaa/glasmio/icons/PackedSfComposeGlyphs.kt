// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.icons

import androidx.collection.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.text.font.FontWeight
import java.io.DataInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Static monochrome outlines from the same packed SFCompose assets used by Android. */
internal data class PackedGlyph(
    val layers: List<GlyphLayer>,
    val bounds: Rect,
    val metrics: SfComposeOutlineMetrics,
) {
    val upm: Float get() = metrics.unitsPerEm
    val outline: Path get() = metrics.outline
}
internal data class GlyphLayer(val path: Path, val opacity: Float, val clears: Boolean)

internal sealed interface PackedGlyphResolution {
    data object Loading : PackedGlyphResolution
    data object Missing : PackedGlyphResolution
    data class Ready(val glyph: PackedGlyph) : PackedGlyphResolution
}

@Composable
internal fun rememberPackedSfComposeGlyph(
    name: String,
    weight: FontWeight,
    features: String,
): PackedGlyphResolution {
    val scale = when (features) {
        "'ss16' 1" -> "large"
        "'ss15' 1" -> "small"
        "" -> "medium"
        else -> return PackedGlyphResolution.Missing
    }
    val language = Locale.getDefault()
    val dark = androidx.compose.material3.MaterialTheme.colorScheme.background.let {
        .2126f * it.red + .7152f * it.green + .0722f * it.blue < .5f
    }
    val request = GlyphKey(name, weight.weight, scale, language, dark)
    // A changed name/variant must get a new state slot; produceState otherwise
    // exposes its previous glyph until the replacement finishes loading.
    return key(request) {
        val cached = packedGlyphs[request]
        val initial = cached?.let { PackedGlyphResolution.Ready(it) } ?: PackedGlyphResolution.Loading
        val value by produceState<PackedGlyphResolution>(initial) {
            if (cached == null) value = withContext(Dispatchers.IO) {
                loadPackedSfComposeGlyph(request)?.let { PackedGlyphResolution.Ready(it) }
                    ?: PackedGlyphResolution.Missing
            }
        }
        value
    }
}

internal data class GlyphKey(val name: String, val weight: Int, val scale: String, val locale: Locale, val dark: Boolean)
private val packedGlyphs = LruCache<GlyphKey, PackedGlyph>(128)
private val publicAssets = Shards("glasmio/sfcompose")
private val privateAssets = Shards("glasmio/sfcompose-private")

internal fun loadPackedSfComposeGlyph(key: GlyphKey): PackedGlyph? {
    packedGlyphs[key]?.let { return it }
    val assets = if (key.name.startsWith("private:")) privateAssets else publicAssets
    val name = assets.names[key.name.removePrefix("private:")] ?: return null
    val data = assets.symbol(name, key.locale, key.dark)
    val samples = data.getJSONObject("scales").getJSONObject(key.scale).getJSONArray("masters")
    val weight = key.weight.coerceIn(100, 900)
    val weights = assets.weights
    val lower = weight / 100 - 1
    val position = weights[lower] + (weights[minOf(lower + 1, 8)] - weights[lower]) * (weight % 100 / 100.0)

    val masters = samples.objects()
    val upper = masters.indexOfFirst { it.getDouble("weight") >= position }
        .let { if (it < 0) masters.lastIndex else it }
    val a = masters[maxOf(0, upper - 1)]
    val b = masters[upper]
    val range = b.getDouble("weight") - a.getDouble("weight")
    val mix = if (range == 0.0) 0.0 else ((position - a.getDouble("weight")) / range).coerceIn(0.0, 1.0)

    val (low, high) = contours(data, a) to contours(data, b)
    check(low.size == high.size)
    val paths = low.zip(high).map { (u, v) ->
        check(u.verbs == v.verbs && u.points.size == v.points.size)
        val path = Path()
        var i = 0
        fun next(): Float { val j = i++; return (u.points[j] + (v.points[j] - u.points[j]) * mix).toFloat() }
        fun x() = next()
        fun y() = -next() // The catalog uses font coordinates, positive y up.
        for (verb in u.verbs) when (verb) {
            'M' -> path.moveTo(x(), y())
            'L' -> path.lineTo(x(), y())
            'Q' -> path.quadraticTo(x(), y(), x(), y())
            'C' -> path.cubicTo(x(), y(), x(), y(), x(), y())
            'Z' -> path.close()
            else -> error("Unexpected SFCompose contour verb $verb")
        }
        check(i == u.points.size)
        path
    }
    val tree = data.optJSONArray("layerTree") ?: data.getJSONObject("metadata").getJSONArray("layerTree")
    fun geometry(node: JSONObject): Path = when (node.getString("type")) {
        "layer" -> Path().apply {
            val indices = node.getJSONArray("components")
            for (i in 0 until indices.length()) addPath(paths[indices.getInt(i)])
        }
        "shapeGroup" -> node.getJSONArray("children").objects().fold(Path()) { result, child ->
            Path.combine(
                if (child.optString("shapeGroupBehavior") == "erase") PathOperation.Difference else PathOperation.Union,
                result, geometry(child),
            )
        }
        "group" -> Path().apply { node.getJSONArray("children").objects().forEach { addPath(geometry(it)) } }
        else -> error("Unknown SFCompose layer type")
    }
    fun layers(nodes: JSONArray): List<GlyphLayer> = nodes.objects().flatMap { node ->
        val mode = node.optString("systemRenderingMode")
        if ((mode.isNotEmpty() && mode != "monochrome") || node.optString("monochrome") == "hidden")
            emptyList()
        else if (node.getString("type") == "group") layers(node.getJSONArray("children"))
        else if (!node.has("monochrome")) emptyList()
        else {
            val style = node.optJSONObject("sourceModeStyles")?.optJSONObject("monochrome")
            val clear = style?.optString("-sfsymbols-clear-behind") == "true" ||
                (style == null && (node.optBoolean("clearBehind") || node.optString("monochrome") == "erase"))
            val opacity = if (style != null) style.optDouble("opacity", 1.0).toFloat()
                else if (node.optString("monochrome") == "erase") 0f
                else (node.optDouble("opacity", 100.0) / 100.0).toFloat()
            listOf(GlyphLayer(geometry(node), opacity.coerceIn(0f, 1f), clear))
        }
    }
    val layers = layers(tree)
    val ink = layers.fold(Path()) { path, layer ->
        val remaining = if (layer.clears) Path.combine(PathOperation.Difference, path, layer.path) else path
        if (layer.opacity > 0f) Path.combine(PathOperation.Union, remaining, layer.path) else remaining
    }
    val bounds = ink.getBounds()
    val upm = data.getDouble("upm").toFloat()
    if (bounds.isEmpty || !upm.isFinite() || upm <= 0f) return null
    // Same master metrics and fallbacks as SFCompose 0.1.2's SymbolAssetStore.
    fun interpolate(left: Double, right: Double): Float =
        (left + (right - left) * mix).toFloat()
    val leftAdvance = a.getDouble("advance")
    val rightAdvance = b.getDouble("advance")
    val capCenter = data.getDouble("capHeight") * 0.5
    val centerX = interpolate(
        a.optDouble("metricCenterX", leftAdvance * 0.5),
        b.optDouble("metricCenterX", rightAdvance * 0.5),
    )
    val centerY = interpolate(
        a.optDouble("metricCenterY", capCenter),
        b.optDouble("metricCenterY", capCenter),
    )
    val metrics = SfComposeOutlineMetrics(
        ink,
        upm,
        interpolate(leftAdvance, rightAdvance),
        Offset(centerX, -centerY),
    )
    return PackedGlyph(layers, bounds, metrics).also { packedGlyphs.put(key, it) }
}

private fun JSONArray.objects() = List(length(), ::getJSONObject)

private data class Contour(val verbs: String, val points: DoubleArray)
private fun JSONArray.contours() = objects().map { contour ->
    val points = contour.getJSONArray("points")
    Contour(contour.getString("verbs"), DoubleArray(points.length(), points::getDouble))
}

/*
 * Packed master expansion follows SFCompose 0.1.2 SymbolPackedOutlines (Bill Heitbrink
 * and contributors, Apache-2.0). Only the two sampled masters are restored here.
 */
private fun contours(data: JSONObject, sample: JSONObject): List<Contour> {
    sample.optJSONArray("contours")?.let { return it.contours() }
    val outlines = data.getJSONArray("outlineMasters")
    val light = outlines.getJSONArray(0).contours()
    val regular = outlines.getJSONArray(1).contours()
    val black = outlines.getJSONArray(2).contours()
    val sampling = sample.getJSONObject("systemSampling")
    val coefficients = sampling.getJSONArray("coefficients")
    val u = coefficients.getDouble(0)
    val b = coefficients.getDouble(1)
    val size = sampling.getDouble("sizeScale")
    val transform = sample.getJSONArray("systemTransform")
    val (a, xy, yx, d, tx) = List(5, transform::getDouble)
    val ty = transform.getDouble(5)
    val determinant = a * d - xy * yx
    val dx = (size - 1.0) * (d * tx - yx * ty) / determinant
    val dy = (size - 1.0) * (xy * tx - a * ty) / determinant
    return regular.mapIndexed { j, reference ->
        Contour(reference.verbs, DoubleArray(reference.points.size) { k ->
            val center = reference.points[k]
            (center + u * (light[j].points[k] - center) + b * (black[j].points[k] - center)) * size +
                if (k % 2 == 0) dx else dy
        })
    }
}

private class Shards(private val prefix: String) {
    private data class Slice(val index: Int, val offset: Int, val length: Int)
    private fun open(name: String): InputStream? = Shards::class.java.classLoader.getResourceAsStream("$prefix/$name")

    val names by lazy {
        open("names.sfc")?.let { stream ->
            GZIPInputStream(stream).bufferedReader().useLines { lines ->
                lines.associate { line -> line.substringBefore('\t') to line.substringAfter('\t') }
            }
        }.orEmpty()
    }
    private val index by lazy {
        GZIPInputStream(checkNotNull(open("index.sfc"))).bufferedReader().use { reader ->
            check(reader.readLine() == "GSFC1")
            reader.lineSequence().associate {
                val (path, i, o, l) = it.split('\t')
                path to Slice(i.toInt(), o.toInt(), l.toInt())
            }
        }
    }
    private fun json(path: String): JSONObject {
        val slice = index.getValue(path)
        val bytes = ByteArray(slice.length)
        DataInputStream(checkNotNull(open("${slice.index}.sfc"))).use {
            it.skipNBytes(slice.offset.toLong())
            it.readFully(bytes)
        }
        return GZIPInputStream(bytes.inputStream()).bufferedReader().use { JSONObject(it.readText()) }
    }
    private val catalog by lazy { json("symbols/index.json") }
    val weights by lazy {
        val values = catalog.getJSONObject("weights")
        listOf("ultralight", "thin", "light", "regular", "medium", "semibold", "bold", "heavy", "black")
            .map { weight -> values.getDouble(values.keys().asSequence().first { it.equals(weight, true) }) }
    }
    fun symbol(name: String, locale: Locale, dark: Boolean): JSONObject {
        val data = json("symbols/$name.json")
        val variants = data.optJSONArray("systemVariants")?.objects().orEmpty()
        if (variants.isEmpty()) return data
        val lightOrDark = if (dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameSystem"
        val tags = listOf(locale.toLanguageTag(),
            locale.language + "-" + locale.script, locale.language + "-" + locale.country, locale.language)
        fun localeRank(v: JSONObject) = if (v.optInt("localization") == 0) tags.size
            else tags.indexOfFirst { it.equals(v.optString("localeTag"), true) }
        val variant = variants
            .filter { localeRank(it) >= 0 && (it.optInt("appearance") == 0 || it.optString("appearanceName") == lightOrDark) }
            .minWithOrNull(compareBy(
                { localeRank(it) },
                { if (it.optString("appearanceName") == lightOrDark) 0 else 1 },
                { listOf(5, 0, 4).indexOf(it.optInt("direction")).let { rank -> if (rank < 0) 3 else rank } },
                { it.getString("id") },
            ))
        return variant?.optString("asset", "")?.takeIf { it.isNotEmpty() && it != "null" }?.let(::json) ?: data
    }
}

/** Requests the same packed static SFCompose asset rendered by [SfIcon]. */
@Composable
fun rememberSfComposeOutline(name: String): Path? = rememberSfComposeOutlineMetrics(name, features = "'ss16' 1")?.outline

/** Static Regular weight with the caller-selected SFCompose optical variant. */
@Composable
fun rememberSfComposeOutlineMetrics(name: String, features: String): SfComposeOutlineMetrics? =
    (rememberPackedSfComposeGlyph(name, FontWeight.Normal, features)
        as? PackedGlyphResolution.Ready)?.glyph?.metrics

/** Stable public-catalog ink, without composition, suitable for a local static monochrome export. */
suspend fun loadSfComposePublicOutline(name: String): Path? {
    if (name.startsWith("private:")) return null
    return withContext(Dispatchers.IO) {
        loadPackedSfComposeGlyph(GlyphKey(name, FontWeight.Normal.weight, "medium", Locale.ROOT, false))?.outline
    }
}
