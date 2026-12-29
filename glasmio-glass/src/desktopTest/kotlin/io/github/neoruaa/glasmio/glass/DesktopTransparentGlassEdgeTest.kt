package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

class DesktopTransparentGlassEdgeTest {
    @Test fun movingToolbarDoesNotReconstructDarkContoursFromTransparentSamples() {
        for (scale in listOf(1f, 1.5f)) {
            val density = Density(scale)
            val moved = mutableStateOf(false)
            val scene = ImageComposeScene(width = 300, height = 235, density = density) {
                val page = rememberLayerBackdrop()
                val backdrop = rememberSharedGlassBackdrop(page, page)
                // The canvas layer has no samples on the right of the artwork. The white
                // below it is real window content, not a color available to the filter.
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Canvas(Modifier.fillMaxSize().layerBackdrop(page, reuseContent = true).trackBackdropPosition(page)) {
                        drawRect(Color(0xffff38c9), Offset(0f, 25f), Size(195f, size.height))
                        drawRect(Color(0xffff9beb), Offset(0f, 25f), Size(145f, size.height))
                        for (x in 20..175 step 30) {
                            drawRect(Color(0xff60204d), Offset(x.toFloat(), 75f), Size(6f, 160f))
                        }
                    }
                    CompositionLocalProvider(LocalGlassColors provides defaultGlassColors(false, Color.Red)) {
                        GlasmioBackdropProvider(backdrop) {
                            with(density) {
                                GlasmioToolbarActionHost(
                                    modifier = Modifier.offset(128.toDp(), 40.toDp()),
                                    presentationTransform = {
                                        if (moved.value) ToolbarActionTransform(1.12f, 1.08f, 21f, 5f)
                                        else ToolbarActionTransform()
                                    },
                                ) {
                                    GlassSurface(
                                        modifier = Modifier.size(108.toDp()),
                                        shape = CircleShape,
                                        style = GlassSurfaceStyle.Navigation,
                                        onClick = {},
                                    ) {
                                        Canvas(Modifier.fillMaxSize()) {
                                            for (x in listOf(-18f, 0f, 18f)) {
                                                drawCircle(Color.Black, 4f, center + Offset(x, 0f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            var frame = 0L
            try {
                repeat(4) { scene.render(frame++ * 16_666_667L).close() }
                moved.value = true
                // Also check the first draw after changing the material transform.
                repeat(3) {
                    scene.render(frame++ * 16_666_667L).use { image ->
                        Bitmap().use { pixels ->
                            check(pixels.allocN32Pixels(image.width, image.height))
                            check(image.readPixels(pixels))
                            var darkest = 255
                            for (y in 42..165) for (x in 215..271) {
                                if (y in 91..119) continue // The actual black ellipsis is intentional.
                                val c = pixels.getColor(x, y)
                                darkest = minOf(darkest, c and 255, (c ushr 8) and 255, (c ushr 16) and 255)
                            }
                            assertTrue(darkest in 217..253,
                                "scale=$scale: expected white under the translucent contour and a soft shadow, min=$darkest")
                        }
                    }
                }
            } finally { scene.close() }
        }
    }
}
