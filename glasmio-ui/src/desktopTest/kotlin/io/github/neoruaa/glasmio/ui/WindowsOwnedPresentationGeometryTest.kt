/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.awt.Frame
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsOwnedPresentationGeometryTest {
    @Test fun maximizedClientIsClampedToTheTaskbarOnANegativeOrigin250PercentMonitor() {
        val viewport = IntSize(4860, 2740)
        val work = ownedClientWorkPixels(
            client = Rectangle(-1928, -8, 1944, 1096),
            workArea = Rectangle(-1920, 0, 1920, 1040),
            viewport = viewport,
        )
        assertEquals(IntRect(20, 20, 4820, 2620), work)
        assertEquals(
            IntOffset(4220, 2470),
            anchoredOwnedPosition(IntOffset(4600, 2600), IntSize(600, 150), viewport, false, work),
        )
        assertEquals(
            IntOffset(20, 20),
            anchoredOwnedPosition(IntOffset(-10, -5), IntSize(600, 150), viewport, false, work),
        )
    }

    @Test fun normalAndRestoreResumeNativePositionPolicyWithoutCachedWorkArea() {
        val viewport = IntSize(1000, 750)
        val requested = IntOffset(925, 700)
        val content = IntSize(180, 100)
        val work = IntRect(25, 15, 975, 700)
        assertEquals(requested, anchoredOwnedPosition(requested, content, viewport, false, null))
        assertEquals(IntOffset(795, 600), anchoredOwnedPosition(requested, content, viewport, false, work))
        assertEquals(requested, anchoredOwnedPosition(requested, content, viewport, false, null))
        assertEquals(IntOffset(820, 650), anchoredOwnedPosition(requested, content, viewport, true, null))
        assertEquals(IntOffset.Zero, anchoredOwnedPosition(IntOffset.Zero, viewport, viewport, false, work))
    }

    @Test fun minimizingAMaximizedOwnerDoesNotReopenItsChild() {
        assertFalse(windowsOwnerIconified(Frame.MAXIMIZED_BOTH))
        assertTrue(windowsOwnerIconified(Frame.MAXIMIZED_BOTH or Frame.ICONIFIED))
        assertFalse(windowsOwnerIconified(Frame.NORMAL))
    }

    @Test fun unreachableAndEmptyWorkAreasDoNotInventScreenCoordinates() {
        assertEquals(null, ownedClientWorkPixels(Rectangle(-800, 0, 640, 480), Rectangle(0, 0, 1920, 1080), IntSize(1600, 1200)))
        assertEquals(null, ownedClientWorkPixels(Rectangle(0, 0, 640, 480), Rectangle(), IntSize(1600, 1200)))
    }

    @Test fun physicalPopupBoundsAt250PercentRetainTheLastPixel() {
        assertEquals(
            Rectangle(101, 53, 153, 100),
            toAwtRect(IntRect(253, 133, 633, 381), IntSize(1200, 800), 480, 320),
        )
    }
    @Test fun offscreenPopupRegionsNeverExtendThePeerClip() {
        assertEquals(
            Rectangle(0, 0, 480, 320),
            toAwtRect(IntRect(-50, -20, 1300, 850), IntSize(1200, 800), 480, 320),
        )
    }
    @Test fun zeroOrCompletelyClippedGeometryDoesNotExposeAWindowHitRegion() {
        assertEquals(Rectangle(), toAwtRect(IntRect(0, 0, 5, 7), IntSize.Zero, 100, 100))
        assertEquals(
            Rectangle(480, 20, 0, 30),
            toAwtRect(IntRect(1201, 50, 1260, 125), IntSize(1200, 800), 480, 320),
        )
    }
}
