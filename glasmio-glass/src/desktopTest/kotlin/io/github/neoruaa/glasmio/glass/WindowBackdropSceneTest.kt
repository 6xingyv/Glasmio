package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.render.drawPlainBackdrop
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WindowBackdropSceneTest {
    private fun Image.argb(x: Int, y: Int): Int = Bitmap().use { bitmap ->
        check(bitmap.allocN32Pixels(width, height))
        check(readPixels(bitmap))
        bitmap.getColor(x, y)
    }

    @Test fun upperGlassSamplesLowerGlassButNotLaterOverlayAndRefreshesBeforeResize() {
        val offset = mutableStateOf(0)
        val color = mutableStateOf(Color.Red)
        val decal = mutableStateOf(true)
        val scene = ImageComposeScene(width = 240, height = 170) {
            GlasmioWindowBackdropScene(
                listOf(
                    WindowSceneLayer("page") {
                        Canvas(Modifier.fillMaxSize()) {
                            drawRect(color.value, Offset(40f + offset.value, 38f), Size(85f, 95f))
                        }
                    },
                    WindowSceneLayer("glass-1") {
                        GlassSurface(
                            modifier = Modifier.offset { IntOffset(offset.value + 38, 34) }.size(92.dp, 80.dp),
                            shape = RoundedCornerShape(16.dp),
                            material = NavigationGlassMaterial.RegularMedium,
                        ) {
                            Box(Modifier.offset(0.dp, 1.dp).size(42.dp, 18.dp).background(Color.Blue))
                        }
                    },
                    WindowSceneLayer("nested glass") {
                        GlasmioWindowBackdropScene(
                            layers = emptyList(),
                            modifier = Modifier.fillMaxSize(),
                        ) { lower ->
                            Box(Modifier.offset(42.dp, 45.dp).size(95.dp, 65.dp).drawPlainBackdrop(
                                backdrop = lower,
                                shape = { RoundedCornerShape(10.dp) },
                                effects = { progressiveBackdropBlur(6.dp.toPx()) },
                            ))
                        }
                    },
                ),
                modifier = Modifier.fillMaxSize(),
            ) { _ ->
                if (decal.value) Box(Modifier.offset(100.dp, 58.dp).size(10.dp, 8.dp).background(Color.Green))
            }
        }
        var frames = 0L
        fun render(): Image {
            repeat(3) { scene.render(++frames * 16_666_667).close() }
            return scene.render(++frames * 16_666_667)
        }
        try {
            val first = render().use { image ->
                val upper = image.argb(65, 77)
                assertTrue((upper and 255) > 110, "blue glass plane was not sampled: ${upper.toUInt().toString(16)}")
                assertTrue(image.argb(105, 61) and 0xffffff == 0x00ff00)
                upper
            }
            decal.value = false
            render().use {
                val upper = it.argb(65, 77)
                assertTrue(upper == first, "later foreground must not feed back")
                assertTrue(it.argb(105, 61) and 0xffffff != 0x00ff00)
            }
            offset.value = 104
            color.value = Color.Green
            scene.constraints = androidx.compose.ui.unit.Constraints.fixed(240, 160)
            render().use {
                assertTrue(it.argb(65, 77).ushr(24) < 25, "detached scene pixels must be clear")
                assertTrue((it.argb(190, 80) and 255) > 100, "moved glass lost its source")
            }
        } finally { scene.close() }
    }

    @Test fun regularGlassDoesNotInventAnOpaqueSourceInTransparentWindow() {
        var popupSize = IntSize.Zero
        val scene = ImageComposeScene(width = 220, height = 160) {
            GlasmioWindowBackdropScene(
                layers = emptyList(),
                modifier = Modifier.fillMaxSize(),
            ) {
                GlassSurface(
                    Modifier.offset(25.dp, 22.dp).size(170.dp, 120.dp).onSizeChanged { popupSize = it },
                    shape = RoundedCornerShape(28.dp),
                    material = NavigationGlassMaterial.RegularMedium,
                ) {}
            }
        }
        try {
            scene.render(16_666_667).close()
            scene.render(33_333_334).use {
                val alpha = it.argb(104, 80).ushr(24)
                assertEquals(IntSize(170, 120), popupSize, "foreground must not expand to window size")
                assertTrue(alpha < 250, "compositor base would be occluded at alpha=$alpha")
            }
        } finally { scene.close() }
    }

    @Test fun foregroundCanSampleACompletedLowerSurfaceAndItsOwnContent() {
        val showGlass = mutableStateOf(true)
        val scene = ImageComposeScene(width = 250, height = 155) {
            GlasmioWindowBackdropScene(
                layers = listOf(
                    WindowSceneLayer("wall") {
                        Box(Modifier.fillMaxSize().background(Color.Red))
                    },
                    WindowSceneLayer("card") {
                        if (showGlass.value) {
                            GlassSurface(
                                Modifier.offset(28.dp, 23.dp).size(86.dp, 88.dp),
                                shape = RoundedCornerShape(15.dp),
                                material = NavigationGlassMaterial.RegularMedium,
                            ) {
                                Box(Modifier.size(28.dp).background(Color.Cyan))
                            }
                        }
                    },
                ),
                modifier = Modifier.fillMaxSize(),
            ) { lower ->
                // The upper plane could be a menu or blur. Shift its sampling window
                // for an exact comparison away from the physically visible lower card.
                Box(Modifier.offset(130.dp, 40.dp).size(84.dp, 57.dp).drawPlainBackdrop(
                    backdrop = lower,
                    shape = { RectangleShape },
                    effects = {},
                    onDrawBackdrop = { draw -> translate(left = 100f) { draw() } },
                ))
            }
        }
        var frame = 0L
        fun render(): Image {
            repeat(2) { scene.render(++frame * 16_666_667).close() }
            return scene.render(++frame * 16_666_667)
        }
        try {
            render().use { image ->
                assertEquals(0xff00ffff.toInt(), image.argb(171, 64))
                assertEquals(image.argb(46, 76), image.argb(146, 76))
                assertNotEquals(0xffff0000.toInt(), image.argb(146, 76))
            }
            showGlass.value = false
            render().use { image ->
                assertEquals(0xffff0000.toInt(), image.argb(171, 64))
                assertEquals(0xffff0000.toInt(), image.argb(146, 76))
            }
        } finally { scene.close() }
    }
}
