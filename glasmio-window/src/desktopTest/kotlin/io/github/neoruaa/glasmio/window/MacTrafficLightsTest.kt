package io.github.neoruaa.glasmio.window

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.EventQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacTrafficLightsTest {
    @Test
    fun backingPixelsBecomeComposeDpExactlyOnce() {
        val expected = MacTrafficLightBounds(14.dp, 10.dp, 70.dp, 26.dp)
        assertEquals(expected, MacCaptionPixels(14.0, 10.0, 70.0, 26.0).toBounds(Density(1f)))
        assertEquals(expected, MacCaptionPixels(28.0, 20.0, 140.0, 52.0).toBounds(Density(2f)))
        assertEquals(expected, MacCaptionPixels(17.5, 12.5, 87.5, 32.5).toBounds(Density(1.25f)))
    }

    @Test
    fun callbackPostsToEdtAndIgnoresRemovedPeerUpdates() {
        val updates = mutableListOf<MacCaptionPixels?>()
        val receiver = MacCaptionReceiver {
            assertTrue(EventQueue.isDispatchThread())
            updates += it
        }
        receiver.onBounds(20.0, 10.0, 100.0, 35.0)
        EventQueue.invokeAndWait {
            assertEquals(MacCaptionPixels(20.0, 10.0, 100.0, 35.0), updates.single())
            receiver.onBounds(0.0, 0.0, 0.0, 0.0)
            receiver.disposed = true
        }
        EventQueue.invokeAndWait { assertEquals(1, updates.size) }
    }

    @Test
    fun unavailableOrMalformedBoundsNeverProduceInsets() {
        assertNull(MacCaptionPixels(0.0, 0.0, 0.0, 0.0).toBounds(Density(2f)))
        assertNull(MacCaptionPixels(20.0, 8.0, 14.0, 42.0).toBounds(Density(2f)))
        assertNull(MacCaptionPixels(4.0, Double.NaN, 98.0, 20.0).toBounds(Density(2f)))
        assertNull(MacCaptionPixels(-2.0, 0.0, 20.0, 20.0).toBounds(Density(2f)))
    }
}
