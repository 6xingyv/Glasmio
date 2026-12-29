package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopDisabledControlsTest {
    @Test
    fun enabledToDisabledButtonDimsExplicitArtworkAndRemovesActivation() {
        SwingUtilities.invokeAndWait {
            val enabled = mutableStateOf(true)
            var calls = 0
            val scene = ImageComposeScene(140, 96, density = Density(1f)) {
                GlasmioTheme(appearance = GlassAppearance(reduceTransparency = true)) {
                    Box(Modifier.fillMaxSize().background(Color.White)) {
                        GlasmioButton(
                            onClick = { calls++ },
                            modifier = Modifier.semantics { contentDescription = "test control" },
                            enabled = enabled.value,
                            backdrop = emptyBackdrop(),
                        ) { Canvas(Modifier.size(24.dp)) { drawRect(Color.Red) } }
                    }
                }
            }
            var nanos = 0L
            fun draw(): Int = scene.render(nanos++ * 16_666_667).use { image ->
                Bitmap.makeFromImage(image).use { bitmap -> bitmap.getColor(25, 22) }
            }
            fun scan(root: SemanticsNode): List<SemanticsNode> = listOf(root) + root.children.flatMap(::scan)
            fun node(): SemanticsNode = scene.semanticsOwners.flatMap { scan(it.unmergedRootSemanticsNode) }.first {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("test control")
            }
            fun click() {
                val point = node().boundsInWindow.center
                for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                    scene.sendPointerEvent(type, point, type = PointerType.Mouse, button = PointerButton.Primary)
                    draw()
                }
            }
            fun key(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                draw()
            }
            try {
                assertEquals(Color.Red.toArgb(), draw())
                click()
                assertEquals(1, calls)
                enabled.value = false
                assertNotEquals(Color.Red.toArgb(), draw())
                assertTrue(node().config.contains(SemanticsProperties.Disabled))
                assertNull(node().config.getOrNull(SemanticsActions.OnClick))
                click()
                key(Key.Tab)
                key(Key.Enter)
                assertFalse(node().config.getOrNull(SemanticsProperties.Focused) == true)
                assertEquals(1, calls)
                enabled.value = true
                assertEquals(Color.Red.toArgb(), draw())
                click()
                assertEquals(2, calls)
            } finally {
                scene.close()
            }
        }
    }
}
