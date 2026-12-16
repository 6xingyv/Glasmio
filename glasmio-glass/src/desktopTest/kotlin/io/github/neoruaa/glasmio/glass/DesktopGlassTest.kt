package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.skiaImageFilter
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.render.*
import io.github.neoruaa.glasmio.glass.render.effects.lens
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real Skia CPU surface, the same SkSL programs and recordings used by Compose Desktop. */
class DesktopGlassTest {
    private fun Image.pixels(): IntArray = Bitmap().use { bitmap ->
        check(bitmap.allocN32Pixels(width, height))
        check(readPixels(bitmap))
        IntArray(width * height) { bitmap.getColor(it % width, it / width) }
    }

    private fun render(filter: ImageFilter): IntArray = Surface.makeRasterN32Premul(96, 64).use { surface ->
        Paint().use { paint ->
            paint.imageFilter = filter
            val count = surface.canvas.saveLayer(0f, 0f, 96f, 64f, paint)
            paint.imageFilter = null
            for (x in 0 until 96 step 4) {
                paint.color = if (x % 8 == 0) -1 else -0x1000000
                surface.canvas.drawRect(x.toFloat(), 0f, x + 4f, 64f, paint)
            }
            surface.canvas.restoreToCount(count)
        }
        surface.makeImageSnapshot().use { it.pixels() }
    }

    @Test fun snapshotsAndBlur() {
        assertTrue(isRuntimeShaderSupported())
        val shader = SkiaProgram("uniform shader content; uniform float gain; half4 main(float2 p) { return content.eval(p) * gain; }")
        shader.setFloatUniform("gain", 1f)
        val bright = skiaEffect(shader, "content")
        shader.setFloatUniform("gain", .2f)
        val dim = skiaEffect(shader, "content")
        assertEquals(255, render(bright)[0] ushr 24)
        assertEquals(51, render(dim)[0] ushr 24)
        assertNull(createAnimatedBlurComposeRenderEffect(Float.NaN))
        val blur = requireNotNull(createAnimatedBlurComposeRenderEffect(5f, TileMode.Clamp, Size(96f, 64f)))
        val blurred = render(blur.skiaImageFilter)
        assertTrue((blurred[32 * 96 + 48] and 255) in 80..180)
        val gradual = render(requireNotNull(createProgressiveBackdropBlurRenderEffect(
            Size(96f, 64f), 8f, 0f, 1f, 0f, 1f)).skiaImageFilter)
        fun contrast(y: Int) = kotlin.math.abs((gradual[y * 96 + 49] and 255) - (gradual[y * 96 + 53] and 255))
        assertTrue(contrast(2) > contrast(54))
    }

    @Test fun skslLensChangesEdgesAndLeavesTheCenterIntact() {
        val scope = object : BackdropEffectScopeImpl() {
            override val shape = RoundedCornerShape(12.dp)
        }
        scope.size = Size(96f, 64f)
        scope.apply { lens(14f, 8f, chromaticAberration = true) }
        val p = render(requireNotNull(scope.renderEffect).skiaImageFilter)
        assertEquals(-1, p[32 * 96 + 49])
        assertTrue((1..10).any { x -> p[32 * 96 + x] != if (x % 8 < 4) -1 else -0x1000000 })
        scope.reset()
        assertNull(scope.renderEffect)
    }

    @Test fun desktopSurfaceSamplesAndRefreshesRealBackground() {
        val color = mutableStateOf(Color.Red)
        val enabled = mutableStateOf(true)
        val scene = ImageComposeScene(width = 200, height = 140) {
            GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                sampledContent = {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(color.value)
                        drawRect(Color.Green, Offset(93f, 0f), Size(8f, size.height))
                    }
                },
                overlayContent = {
                    if (enabled.value) GlassSurface(
                        modifier = Modifier.align(Alignment.Center).size(128.dp, 66.dp),
                        shape = RoundedCornerShape(28.dp),
                        material = NavigationGlassMaterial.RegularMedium,
                    ) {}
                },
            )
        }
        var frame = 0L
        fun next(): IntArray {
            repeat(2) { scene.render(frame++ * 16_666_667L).close() }
            return scene.render(frame++ * 16_666_667L).use { it.pixels() }
        }
        try {
            val first = next()
            val center = 70 * 200 + 97
            assertEquals(0xffff0000.toInt(), first[0])
            assertNotEquals(0xff00ff00.toInt(), first[center])
            color.value = Color.Blue
            val second = next()
            assertEquals(0xff0000ff.toInt(), second[0])
            // Both edges and the interior must sample real, current pixels. A
            // viewport-clipped atlas silently returns opaque grey at the far edge.
            for (x in listOf(41, 85, 145, 158)) {
                val before = first[70 * 200 + x]
                val after = second[70 * 200 + x]
                assertTrue(((before ushr 16) and 255) - (before and 255) > 40, "red at $x")
                assertTrue((after and 255) - ((after ushr 16) and 255) > 40, "blue at $x")
            }
            assertNotEquals(first[70 * 200 + 85], first[70 * 200 + 60])
            enabled.value = false
            assertEquals(0xff00ff00.toInt(), next()[center])
            enabled.value = true
            assertNotEquals(0xff00ff00.toInt(), next()[center])
        } finally {
            scene.close()
        }
    }

    @Test fun twoRateModalKeepsBothFarEdgesAcrossResizes() {
        val large = mutableStateOf(true)
        val color = mutableStateOf(Color.Red)
        val scene = ImageComposeScene(width = 400, height = 380) {
            GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                sampledContent = { Canvas(Modifier.fillMaxSize()) { drawRect(color.value) } },
                overlayContent = {
                    GlassSurface(
                        modifier = Modifier.align(Alignment.Center)
                            .size(if (large.value) 300.dp else 210.dp, if (large.value) 285.dp else 202.dp),
                        shape = RoundedCornerShape(28.dp),
                        material = NavigationGlassMaterial.RegularMedium,
                    ) {}
                },
            )
        }
        var frame = 0L
        try {
            for (step in 0..3) {
                large.value = step != 1
                color.value = if (step % 2 == 0) Color.Red else Color.Blue
                repeat(2) { scene.render(frame++ * 16_666_667L).close() }
                val pixels = scene.render(frame++ * 16_666_667L).use { it.pixels() }
                val right = if (large.value) 331 else 282
                val bottom = if (large.value) 308 else 271
                for (x in listOf(122, 200, right)) for (y in listOf(117, 190, bottom)) {
                    val pixel = pixels[y * 400 + x]
                    val difference = ((pixel ushr 16) and 255) - (pixel and 255)
                    assertTrue(if (step % 2 == 0) difference > 40 else difference < -40,
                        "frame=$step at ($x,$y): ${pixel.toUInt().toString(16)}")
                }
            }
        } finally { scene.close() }
    }
}
