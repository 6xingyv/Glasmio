package io.github.neoruaa.glasmio.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopInteractionTest {
    @Test fun horizontalKeysFollowDirectionAndVerticalKeysStayAbsolute() {
        val range = 0f..100f
        assertEquals(45f, desktopSliderTarget(Key.DirectionLeft, false, 50f, range))
        assertEquals(55f, desktopSliderTarget(Key.DirectionLeft, true, 50f, range))
        assertEquals(45f, desktopSliderTarget(Key.DirectionRight, true, 50f, range))
        assertEquals(55f, desktopSliderTarget(Key.DirectionUp, true, 50f, range))
        assertEquals(45f, desktopSliderTarget(Key.DirectionDown, false, 50f, range))
        assertNull(desktopSliderTarget(Key.Tab, false, 50f, range))
    }

    @Test fun homeEndAndArrowKeysRespectCustomBounds() {
        val range = -60f..12f
        assertEquals(-60f, desktopSliderTarget(Key.MoveHome, false, 0f, range))
        assertEquals(12f, desktopSliderTarget(Key.MoveEnd, true, 0f, range))
        assertEquals(12f, desktopSliderTarget(Key.DirectionUp, true, 11f, range))
        assertEquals(-60f, desktopSliderTarget(Key.DirectionDown, false, -59f, range))
    }

    @Test fun tapbacksUseRealAnimatedWebpAndRetainIndependentFrames() = runBlocking {
        for (artwork in GlasmioMessageReactionArtwork.entries) {
            var first: ImageBitmap? = null
            var hash = 0
            var different = false
            var count = 0
            playTapback(artwork) { image, duration ->
                assertTrue(duration > 0)
                assertEquals(132, image.width)
                assertEquals(132, image.height)
                if (count == 0) {
                    first = image
                    hash = image.toPixelMap().buffer.contentHashCode()
                } else if (!different) {
                    different = hash != image.toPixelMap().buffer.contentHashCode()
                }
                count++
            }
            assertTrue(count > 1 && different, artwork.name)
            assertEquals(hash, checkNotNull(first).toPixelMap().buffer.contentHashCode())
        }
    }
}
