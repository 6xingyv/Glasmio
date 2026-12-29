package io.github.neoruaa.glasmio.scaffold

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopOverscrollReleaseTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun realWheelEventAtLowerEdgeRestoresContentInsideRoundedClip() {
        lateinit var scene: ImageComposeScene
        var logicalScroll = 38f
        val range = 40f
        var timeNanos = 0L
        fun frame(): Int = scene.render(timeNanos.also { timeNanos += 16_666_667L }).use { image ->
            Bitmap.makeFromImage(image).use { it.getColor(120, 197) }
        }
        SwingUtilities.invokeAndWait {
            scene = ImageComposeScene(width = 240, height = 200, density = Density(1.25f),
                coroutineContext = Dispatchers.Main.immediate) {
                val scroll = rememberScrollableState { delta ->
                    val next = (logicalScroll - delta).coerceIn(0f, range)
                    (logicalScroll - next).also { logicalScroll = next }
                }
                Box(Modifier.fillMaxSize().background(Color.Blue)
                    .clip(RoundedCornerShape(16.dp))) {
                    GlasmioOverscrollHost {
                        Box(Modifier.fillMaxSize()
                            .scrollable(scroll, Orientation.Vertical)
                            .background(Color.Red))
                    }
                }
            }
        }
        try {
            SwingUtilities.invokeAndWait {
                assertEquals(Color.Red.toArgb(), frame())
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(120f, 80f),
                    scrollDelta = Offset(0f, 5f), type = PointerType.Mouse)
            }
            var sawStretch = false
            repeat(45) {
                // Let the actual EDT wheel timeout/dispatch run; feed the scene its own frames.
                Thread.sleep(16)
                SwingUtilities.invokeAndWait {
                    val color = frame()
                    if (color == Color.Blue.toArgb()) sawStretch = true
                }
            }
            assertTrue(sawStretch, "The wheel must cross the edge and exercise the visual spring")
            SwingUtilities.invokeAndWait {
                assertEquals(range, logicalScroll)
                assertEquals(Color.Red.toArgb(), frame())
                scene.render(timeNanos).use { image ->
                    Bitmap.makeFromImage(image).use { assertEquals(Color.Blue.toArgb(), it.getColor(0, 0)) }
                }
            }
        } finally {
            SwingUtilities.invokeAndWait { scene.close() }
        }
    }

    @Test
    fun wheelAndPreciseScrollSettleWithoutAReleaseEventAndKeepConsumedPixels() = runTest {
        val clock = BroadcastFrameClock()
        val effect = GlasmioOverscrollEffect().apply {
            y.range = 300f
            launchAnimation = { block ->
                backgroundScope.launch(clock, start = CoroutineStart.UNDISPATCHED, block = block)
            }
        }
        effect.onNonTouchInput()
        var scrolled = Offset.Zero
        val first = Offset(0f, -88f)
        effect.applyToScroll(first, NestedScrollSource.UserInput) { delta ->
            assertEquals(first, delta)
            scrolled += Offset(0f, -20f) // scroll to the end before the wheel overshoots
            scrolled
        }
        assertTrue(effect.y.offset < 0f)
        assertEquals(Offset(0f, -20f), scrolled)
        val beforeMomentum = effect.y.offset
        advanceTimeBy(90)
        effect.onNonTouchInput()
        effect.applyToScroll(Offset(0f, -11.5f), NestedScrollSource.UserInput) { Offset.Zero }
        assertTrue(effect.y.offset < beforeMomentum)
        val afterMomentum = effect.y.offset
        advanceTimeBy(90)
        runCurrent()
        clock.sendFrame(0)
        assertEquals(afterMomentum, effect.y.offset) // last pulse kept control
        effect.onDragInput() // A button press with no drag must not cancel this release.
        advanceTimeBy(120)
        runCurrent()
        repeat(80) { frame -> clock.sendFrame((frame + 1) * 16_666_667L); runCurrent() }
        assertEquals(0f, effect.y.offset)
        assertEquals(Offset(0f, -20f), scrolled)
        assertEquals(Offset(0f, 6f), effect.applyToScroll(Offset(0f, 6f), NestedScrollSource.UserInput) { it })
        assertEquals(0f, effect.y.offset)
    }

    @Test
    fun aNewTouchDragOwnsTheStretchUntilGestureRelease() = runTest {
        val clock = BroadcastFrameClock()
        val effect = GlasmioOverscrollEffect().apply {
            y.range = 300f
            launchAnimation = { block ->
                backgroundScope.launch(clock, start = CoroutineStart.UNDISPATCHED, block = block)
            }
        }
        effect.onNonTouchInput()
        effect.applyToScroll(Offset(0f, 35f), NestedScrollSource.UserInput) { Offset.Zero }
        effect.onDragInput()
        effect.applyToScroll(Offset(0f, 8f), NestedScrollSource.UserInput) { Offset.Zero }
        val held = effect.y.offset
        advanceTimeBy(300)
        runCurrent()
        clock.sendFrame(0)
        assertEquals(held, effect.y.offset)
        effect.applyToFling(Velocity.Zero) { Velocity.Zero }
        repeat(80) { frame -> clock.sendFrame((frame + 1) * 16_666_667L); runCurrent() }
        assertEquals(0f, effect.y.offset)
    }
}
