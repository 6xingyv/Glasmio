// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.FrameWindowScope
import io.github.neoruaa.glasmio.glass.GlasmioPrivateWindowOptics
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.image.BufferedImage
import java.awt.RenderingHints
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val GeometryWords = 12
private const val RefreshMillis = 2500L
private const val MaxRasterSide = 320
private const val MaxWallpaperBytes = 64 * 1024 * 1024L

internal data class WallpaperRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun intersection(other: WallpaperRect): WallpaperRect? =
        WallpaperRect(maxOf(left, other.left), maxOf(top, other.top),
            minOf(right, other.right), minOf(bottom, other.bottom)).takeIf { it.width > 0 && it.height > 0 }
}

private data class WallpaperGeometry(val client: WallpaperRect, val monitor: WallpaperRect, val desktop: WallpaperRect)

private data class WallpaperSource(
    val file: Path,
    val placement: Int,
    val desktopColor: Color,
    val monitor: WallpaperRect,
)

internal data class WallpaperRaster(val image: ImageBitmap, val sourceWidth: Int, val sourceHeight: Int)

/**
 * A wallpaper-based approximation, not a recording of DWM Mica. Its private sampled layer never replaces the actual native window background.
 */
class WindowsWallpaperMica internal constructor(
    private val raster: WallpaperRaster,
    private val placement: Int,
    private val desktopColor: Color,
    private val clientX: Int,
    private val clientY: Int,
    private val area: WallpaperRect,
    private val coverage: WallpaperRect,
) {
    @Composable
    fun ProvideOptics(dark: Boolean, content: @Composable () -> Unit) {
        val draw = remember(this, dark) {
            val render: DrawScope.() -> Unit = { renderOpticalSource(dark) }
            render
        }
        GlasmioPrivateWindowOptics(sampleOnly = draw, content = content)
    }

    internal fun DrawScope.renderOpticalSource(dark: Boolean) {
        val iw = raster.sourceWidth.toFloat()
        val ih = raster.sourceHeight.toFloat()
        val aw = area.width.toFloat()
        val ah = area.height.toFloat()
        val factor = when (placement) {
            3 -> min(aw / iw, ah / ih)
            4, 5 -> max(aw / iw, ah / ih)
            else -> 1f
        }
        val width = if (placement == 2) aw else iw * factor
        val height = if (placement == 2) ah else ih * factor
        val x = (area.left - clientX).toFloat()
        val y = (area.top - clientY).toFloat()
        val tint = if (dark) Color(0xFF202020).copy(alpha = .78f) else Color(0xFFF4F4F4).copy(alpha = .76f)
        val tiled = tile
        // Keep the original monitor-sized wallpaper UVs. Move only the output
        // clip in client pixels; a trimmed visible area is never a new viewport.
        clipRect(
            (coverage.left - clientX).toFloat(), (coverage.top - clientY).toFloat(),
            (coverage.right - clientX).toFloat(), (coverage.bottom - clientY).toFloat(),
        ) {
            drawRect(desktopColor)
            if (tiled != null) {
                val sx = iw / raster.image.width
                val sy = ih / raster.image.height
                val tileDrawSize = Size(size.width / sx, size.height / sy)
                withTransform({ translate(x, y); scale(sx, sy, Offset.Zero) }) {
                    drawRect(tiled, topLeft = Offset(-x / sx, -y / sy), size = tileDrawSize)
                }
            } else {
                drawImage(
                    raster.image,
                    dstOffset = IntOffset((x + (aw - width) * .5f).roundToInt(), (y + (ah - height) * .5f).roundToInt()),
                    dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)),
                    filterQuality = FilterQuality.Low,
                )
            }
            drawRect(tint)
        }
    }

    private val tile = if (placement == 1)
        ShaderBrush(ImageShader(raster.image, TileMode.Repeated, TileMode.Repeated)) else null
}

/** Keeps [content] mounted while an optical input is temporarily unavailable. */
@Composable
fun WindowsWallpaperMicaOptics(
    wallpaper: WindowsWallpaperMica?,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    val sample = remember(wallpaper, dark) {
        wallpaper?.let { source ->
            val draw: DrawScope.() -> Unit = { with(source) { renderOpticalSource(dark) } }
            draw
        }
    }
    GlasmioPrivateWindowOptics(sampleOnly = sample, content = content)
}

@Composable
fun FrameWindowScope.rememberWindowsWallpaperMica(enabled: Boolean): WindowsWallpaperMica? {
    val owner = window
    val supported = remember { System.getProperty("os.name", "").startsWith("Windows 11") }
    val active = enabled && supported
    val wakeups = remember(owner) { Channel<Unit>(Channel.CONFLATED) }
    var peer by remember(owner) { mutableStateOf<Pointer?>(null) }
    DisposableEffect(owner, active) {
        if (!active) {
            peer = null
            onDispose { }
        } else {
            fun wake() {
                peer = if (owner.isDisplayable && owner.isShowing)
                    runCatching { Native.getWindowPointer(owner) }.getOrNull() else null
                wakeups.trySend(Unit)
            }
            val placement = object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) = wake()
                override fun componentResized(e: ComponentEvent) = wake()
                override fun componentShown(e: ComponentEvent) = wake()
                override fun componentHidden(e: ComponentEvent) = wake()
            }
            val hierarchy = HierarchyListener { e ->
                if (e.changeFlags and (HierarchyEvent.DISPLAYABILITY_CHANGED or HierarchyEvent.SHOWING_CHANGED).toLong() != 0L)
                    wake()
            }
            val state = java.awt.event.WindowStateListener { wake() }
            owner.addComponentListener(placement)
            owner.addHierarchyListener(hierarchy)
            owner.addWindowStateListener(state)
            wake()
            onDispose {
                owner.removeComponentListener(placement)
                owner.removeHierarchyListener(hierarchy)
                owner.removeWindowStateListener(state)
            }
        }
    }
    val hwnd = peer
    val material by produceState<WindowsWallpaperMica?>(null, active, hwnd) {
        value = null
        if (!active || hwnd == null) return@produceState
        val bridge = appWindowAbi ?: return@produceState
        val cache = WallpaperRasterCache()
        var nextRefresh = 0L
        var source: WallpaperSource? = null
        var raster: WallpaperRaster? = null
        var lastGeometry: WallpaperGeometry? = null
        var lastSource: WallpaperSource? = null
        var lastRaster: WallpaperRaster? = null
        while (isActive) {
            val geometry = withContext(Dispatchers.IO) { wallpaperGeometry(bridge, hwnd) }
            val now = System.nanoTime()
            if (geometry != null && (now >= nextRefresh ||
                lastGeometry?.let { geometry.monitor != it.monitor || geometry.desktop != it.desktop } != false)) {
                val loaded = withContext(Dispatchers.IO) {
                    wallpaperSource(bridge, hwnd)?.let { it to cache.get(it.file) }
                }
                source = loaded?.first
                raster = loaded?.second
                nextRefresh = now + RefreshMillis * 1_000_000
            }
            if (lastGeometry != geometry || lastSource != source || lastRaster !== raster) {
                val input = source
                val image = raster
                val area = if (input?.placement == 5) geometry?.desktop else geometry?.monitor
                val coverage = geometry?.client?.let { area?.intersection(it) }
                value = if (geometry != null && input != null && image != null && area != null && coverage != null &&
                    (input.placement == 5 || input.monitor == geometry.monitor)
                ) WindowsWallpaperMica(image, input.placement, input.desktopColor, geometry.client.left, geometry.client.top,
                    area, coverage)
                else null
                lastGeometry = geometry
                lastSource = source
                lastRaster = raster
            }
            // Re-anchor on movement; a low-rate refresh covers Shell wallpaper, slideshow,
            // display layout and accessibility changes without global hooks or per-frame IO.
            withTimeoutOrNull(RefreshMillis) { wakeups.receive() }
            delay(55)
        }
    }
    return material
}

private fun geometryFrom(v: IntArray): WallpaperGeometry? {
    val client = WallpaperRect(v[0], v[1], v[0] + v[2], v[1] + v[3])
    val monitor = WallpaperRect(v[4], v[5], v[6], v[7])
    val desktop = WallpaperRect(v[8], v[9], v[10], v[11])
    return WallpaperGeometry(client, monitor, desktop).takeIf {
        listOf(client, monitor, desktop).all { it.width in 1..131_072 && it.height in 1..131_072 }
    }
}

private fun wallpaperGeometry(bridge: WindowsAppWindowBridge, hwnd: Pointer): WallpaperGeometry? =
    try {
        val v = IntArray(GeometryWords)
        if (bridge.glasmio_appwindow_wallpaper_geometry(hwnd, v, v.size) == 0) geometryFrom(v) else null
    } catch (_: LinkageError) {
        null // Historical explicit caption DLLs keep the original Mica path.
    }

private fun wallpaperSource(bridge: WindowsAppWindowBridge, hwnd: Pointer): WallpaperSource? {
    return try {
    val v = IntArray(GeometryWords + 2)
    val maxChars = 32_768
    Memory((maxChars * Native.WCHAR_SIZE).toLong()).use { path ->
        if (bridge.glasmio_appwindow_wallpaper_source(hwnd, v, v.size, path, maxChars) != 0) return null
        val geometry = geometryFrom(v) ?: return null
        if (v[12] !in 0..5) return null
        val color = v[13]
        WallpaperSource(
            Path.of(path.getWideString(0)),
            v[12],
            Color(color and 255, (color ushr 8) and 255, (color ushr 16) and 255),
            geometry.monitor,
        )
    }
} catch (_: LinkageError) {
    null
} catch (_: RuntimeException) {
    null
    }
}

private class WallpaperRasterCache {
    private data class Key(val path: Path, val bytes: Long, val modified: java.nio.file.attribute.FileTime)
    private var key: Key? = null
    private var raster: WallpaperRaster? = null

    fun get(path: Path): WallpaperRaster? {
        return try {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
        if (!attrs.isRegularFile || attrs.size() !in 1L..MaxWallpaperBytes) return null
        val current = Key(path, attrs.size(), attrs.lastModifiedTime())
        if (key != current) {
            key = current
            raster = null
            raster = readWallpaper(path)
        }
        raster
    } catch (_: Exception) {
        null // Missing, unsupported or unreadable wallpaper: retain real native Mica/fill.
        }
    }
}

private fun readWallpaper(path: Path): WallpaperRaster? {
    // Use a file-backed stream, not ImageIO's global cache settings or disk cache.
    javax.imageio.stream.FileImageInputStream(path.toFile()).use { stream ->
        val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: return null
        try {
            reader.setInput(stream, true, true)
            val width = reader.getWidth(0)
            val height = reader.getHeight(0)
            if (width !in 1..32_768 || height !in 1..32_768 ||
                width.toLong() * height > 96_000_000L) return null
            val factor = min(1.0, MaxRasterSide.toDouble() / max(width, height))
            val subsample = max(1, max(width, height) / (MaxRasterSide * 2))
            val params = reader.defaultReadParam.apply { setSourceSubsampling(subsample, subsample, 0, 0) }
            val decoded = reader.read(0, params) ?: return null
            val w = ceil(width * factor).toInt().coerceAtLeast(1)
            val h = ceil(height * factor).toInt().coerceAtLeast(1)
            val blurred = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE)
            val g = blurred.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(decoded, 0, 0, w, h, null)
            } finally {
                g.dispose()
                decoded.flush()
            }
            // Separable three-box Gaussian approximation over a bounded cached raster.
            // There is no sampling of other windows and no GPU readback at any point.
            val source = (blurred.raster.dataBuffer as java.awt.image.DataBufferInt).data
            val scratch = IntArray(source.size)
            val radius = (max(w, h) / 44).coerceAtLeast(1)
            repeat(3) {
                blurWallpaperAxis(source, scratch, w, h, radius, horizontal = true)
                blurWallpaperAxis(scratch, source, w, h, radius, horizontal = false)
            }
            return WallpaperRaster(blurred.toComposeImageBitmap(), width, height)
        } finally {
            reader.dispose()
        }
    }
}

private fun blurWallpaperAxis(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
    val length = if (horizontal) width else height
    val lines = if (horizontal) height else width
    val stride = if (horizontal) 1 else width
    val divisor = radius * 2 + 1
    for (line in 0 until lines) {
        val origin = if (horizontal) line * width else line
        var a = 0
        var r = 0
        var g = 0
        var b = 0
        fun accumulate(index: Int, sign: Int) {
            val value = input[origin + index.coerceIn(0, length - 1) * stride]
            a += (value ushr 24) * sign
            r += ((value ushr 16) and 255) * sign
            g += ((value ushr 8) and 255) * sign
            b += (value and 255) * sign
        }
        for (i in -radius..radius) accumulate(i, 1)
        for (i in 0 until length) {
            output[origin + i * stride] =
                ((a / divisor) shl 24) or ((r / divisor) shl 16) or ((g / divisor) shl 8) or (b / divisor)
            accumulate(i - radius, -1)
            accumulate(i + radius + 1, 1)
        }
    }
}