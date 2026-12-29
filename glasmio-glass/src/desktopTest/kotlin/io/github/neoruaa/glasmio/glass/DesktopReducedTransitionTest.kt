package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kyant.shapes.UnevenRoundedRectangle
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopReducedTransitionTest {
    @Test fun scaledSharedSourceRemainsLiveAcrossWideSheetAt150Percent() {
        val width = 1630
        val height = 1180
        val sheetHeight = 590
        val density = Density(1.5f)
        val step = mutableIntStateOf(0)
        val scene = ImageComposeScene(width = width, height = height, density = density) {
            val source = rememberLayerBackdrop()
            val shared = rememberSharedGlassBackdrop(source, source)
            val art = rememberGraphicsLayer()
            val shape = UnevenRoundedRectangle(24.dp, 24.dp, 24.dp, 24.dp)
            val reduced = step.intValue in 1..2
            val panelHeight = with(density) { (sheetHeight + 8 * step.intValue).toDp() }
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val zoom = .96f - .02f * step.intValue
                    scaleX = zoom
                    scaleY = zoom
                    this.shape = shape
                    clip = true
                }) {
                    Canvas(
                        Modifier.fillMaxSize().layerBackdrop(source, reuseContent = true)
                            .trackBackdropPosition(source),
                    ) {
                        drawRect(if (step.intValue % 2 == 0) Color.Red else Color.Blue)
                        for (x in 0 until width step 160) {
                            drawRect(Color.Green.copy(alpha = .35f), Offset(x.toFloat(), 0f), Size(35f, size.height))
                        }
                    }
                }
                Canvas(
                    Modifier.fillMaxSize().drawWithContent {
                        art.record { this@drawWithContent.drawContent() }
                    }.graphicsLayer(),
                ) {
                    drawRect(Color.Yellow.copy(alpha = .75f),
                        Offset(width * .10f, height * .10f), Size(width * .29f, height * .70f))
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(panelHeight)
                        .graphicsLayer { this.shape = shape; shadowElevation = 4.dp.toPx(); clip = true }
                        .background(Color(0xff222222))
                        .drawWithContent {
                            drawContent()
                            if (art.size.width > 0) {
                                val scale = size.width / art.size.width
                                withTransform({ scale(scale, scale, Offset.Zero) }) { drawLayer(art) }
                            }
                        },
                ) {
                    CompositionLocalProvider(
                        LocalDensity provides if (reduced) Density(.75f) else density,
                        LocalGlassColors provides defaultGlassColors(false, Color.Red),
                    ) {
                        GlassSurface(
                            modifier = if (reduced) Modifier.fillMaxSize().reducedOutput() else Modifier.fillMaxSize(),
                            shape = shape,
                            style = GlassSurfaceStyle.Navigation,
                            backdrop = shared,
                            backdropSamplingScale = if (reduced) .5f else null,
                        ) {}
                    }
                }
            }
        }
        var frame = 0L
        try {
            for (i in 0..3) {
                step.intValue = i
                repeat(2) { scene.render(frame++ * 16_666_667L).close() }
                scene.render(frame++ * 16_666_667L).use { rendered ->
                    Bitmap().use { bitmap ->
                        check(bitmap.allocN32Pixels(width, height))
                        check(rendered.readPixels(bitmap))
                        // The opaque separator hides the original source, so only a live
                        // glass capture can transfer its alternating red/blue after resize.
                        val row = height - sheetHeight / 2
                        val capturedRight = width * (1f + .96f - .02f * i) / 2f
                        for (x in listOf(110, 655, 820, 960, 1000, 1290, 1500, (capturedRight - 29f).toInt())) {
                            val pixel = bitmap.getColor(x, row)
                            val redMinusBlue = ((pixel ushr 16) and 255) - (pixel and 255)
                            assertTrue(if (i % 2 == 0) redMinusBlue > 45 else redMinusBlue < -45,
                                "frame=$i x=$x color=${pixel.toUInt().toString(16)}")
                        }
                        // At the end of the motion this point is outside the scaled
                        // page recording. Keep the separator visible, not invented samples.
                        if (i == 3) assertEquals(0xff222222.toInt(), bitmap.getColor(1580, row))
                    }
                }
            }
        } finally {
            scene.close()
        }
    }

    private fun Modifier.reducedOutput() = layout { child, bounds ->
        val w = bounds.maxWidth
        val h = bounds.maxHeight
        val placeable = child.measure(Constraints.fixed((w + 1) / 2, (h + 1) / 2))
        layout(w, h) {
            placeable.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = w / placeable.width.coerceAtLeast(1).toFloat()
                scaleY = h / placeable.height.coerceAtLeast(1).toFloat()
                compositingStrategy = CompositingStrategy.Offscreen
            }
        }
    }
}
