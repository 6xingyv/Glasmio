package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.render.SkiaProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint

class DesktopContactFieldTest {
    @Test
    fun disconnectedContoursHaveNoConnectingEdge() {
        val points = Path().apply {
            addRect(Rect(0f, 0f, 20f, 10f))
            addRect(Rect(100f, 10f, 120f, 20f))
        }.approximate(.125f)
        assertEquals(0f, points.first())
        assertEquals(1f, points[points.size - 3])
        assertEquals(1, (3 until points.size step 3).count { points[it - 3] == points[it] })
        val edges = NavigationContactContour(points).edges
        assertEquals(8 * 6, edges.size)
        for (i in edges.indices step 6) assertTrue(abs(edges[i] - edges[i + 2]) <= 20f)
    }

    @Test
    fun arcsAreBoundedByPixelErrorAndInflectedCubicsDoNotCollapse() {
        val circle = Path().apply { addOval(Rect(-40f, -40f, 40f, 40f)) }
        val edges = NavigationContactContour(circle.approximate(.125f)).edges
        assertTrue(edges.isNotEmpty())
        for (i in edges.indices step 6) {
            val x = (edges[i] + edges[i + 2]) * .5f
            val y = (edges[i + 1] + edges[i + 3]) * .5f
            assertEquals(40f, hypot(x, y), .125f)
        }
        val s = Path().apply {
            moveTo(0f, 0f)
            cubicTo(20f, 90f, 40f, -90f, 60f, 0f)
        }.approximate(.125f)
        val ys = (2 until s.size step 3).map { s[it] }
        assertTrue(ys.min() < -25f && ys.max() > 25f)
    }

    @Test
    fun fieldShaderSnapshotsSignedDataAndInterpolatesLinearly() {
        val values = floatArrayOf(-8f, -1f, 0f, 1f, 4f, 0f, 1f, 1f)
        fieldShader(values, 2, 1).use { field ->
            values.fill(0f)
            val info = ImageInfo(1, 1, ColorType.RGBA_F16, ColorAlphaType.PREMUL)
            Bitmap().use { bitmap ->
                assertTrue(bitmap.allocPixels(info))
                Canvas(bitmap).use { canvas ->
                    canvas.translate(-.5f, 0f)
                    Paint().use { paint ->
                        paint.shader = field
                        paint.blendMode = BlendMode.SRC
                        canvas.drawPaint(paint)
                    }
                }
                val pixels = ByteBuffer.wrap(requireNotNull(bitmap.readPixels(info, 8, 0, 0)))
                    .order(ByteOrder.nativeOrder()).asShortBuffer()
                fun sample(i: Int) = java.lang.Float.float16ToFloat(pixels.get(i))
                assertEquals(-2f, sample(0), .001f)
                assertEquals(-.5f, sample(1), .001f)
                assertEquals(.5f, sample(2), .001f)
                assertEquals(1f, sample(3), 0f)
            }
        }
    }

    @Test
    fun reusingScratchStorageDoesNotReuseAStaleShader() {
        val field = NavigationContactField()
        fun grid(x: Float) = field.grid(NavigationContactContour(Path().apply {
            addRect(Rect(x, 0f, x + 32f, 16f))
        }.approximate(.125f)), 4f)
        val first = grid(0f)
        val shader = field.input(first)
        assertSame(shader, field.input(grid(0f)))
        grid(10f)
        grid(20f)
        val recycled = grid(30f)
        assertSame(first, recycled)
        assertNotSame(shader, field.input(recycled))
        assertTrue(recycled.rgba.indices.step(4).any { recycled.rgba[it] < 0f })
    }

    @Test
    fun roundedOutlineReusesAFieldWithEnoughBand() {
        val outline = NavigationGlassOutlineShape(RoundedCornerShape(8.dp))
        fun field(band: Float) = requireNotNull(
            outline.nativeField(Size(32f, 16f), LayoutDirection.Ltr, Density(1f), band)
        )
        val first = field(8f)
        assertSame(first, field(4f))
        assertNotSame(first, field(16f))
        assertFilledAt(first, 8, 8)
    }

    @Test
    fun detachedCapsulesKeepTheGapInBothPathAndShader() {
        fun capsule(x: Float) = LiquidContactCapsule(Size(32f, 16f), Rect(x, 0f, x + 32f, 16f))
        val union = requireNotNull(NavigationNativeUnion.create(capsule(0f), capsule(64f), 8f))
        val edges = NavigationContactContour(union.path.approximate(.125f)).edges
        assertTrue(edges.isNotEmpty())
        for (i in edges.indices step 6) assertTrue(abs(edges[i] - edges[i + 2]) <= 32f)
        val field = union.shaderField(Offset(1f, 1f), Offset.Zero)
        assertFilledAt(field, 8, 8, gap = 48)
    }

    private fun assertFilledAt(field: NativeGlassFilterField, x: Int, y: Int, gap: Int? = null) {
        val program = SkiaProgram(field.shaderFunctions + """
            half4 main(float2 point) {
                return navigationGlassField(point).x < 0.0 ? half4(1) : half4(0);
            }
        """)
        program.builder.use {
            field.configure(program)
            Bitmap().use { bitmap ->
                assertTrue(bitmap.allocPixels(ImageInfo(96, 16, ColorType.RGBA_8888, ColorAlphaType.PREMUL)))
                Canvas(bitmap).use { canvas ->
                    Paint().use { paint ->
                        program.snapshot().use { shader ->
                            paint.shader = shader
                            paint.blendMode = BlendMode.SRC
                            canvas.drawPaint(paint)
                        }
                    }
                }
                assertEquals(-1, bitmap.getColor(x, y))
                if (gap != null) assertEquals(0, bitmap.getColor(gap, y))
            }
        }
    }
}
