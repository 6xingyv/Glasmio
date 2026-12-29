// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.window

import androidx.compose.ui.unit.IntRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsNativeCaptionTest {
    @Test
    fun ltrReservesPhysicalRightOnlyAt125Percent() {
        val result = captionSafeArea(intArrayOf(120, 920, 0, 1094, 38, 1100, 720, 0))!!
        assertEquals(IntRect(920, 0, 1094, 38), result.buttonsPx)
        assertEquals(0, result.leftPx)
        assertEquals(180, result.rightPx)
        assertEquals(38, result.topPx)
        assertEquals(120, result.dpi)
    }

    @Test
    fun mirroredControlsKeepPhysicalLeftAtMixedMonitorDpi() {
        val result = captionSafeArea(intArrayOf(192, 3, 0, 270, 55, 900, 520, 1))!!
        assertEquals(270, result.leftPx)
        assertEquals(0, result.rightPx)
        assertEquals(55, result.topPx)
        assertTrue(result.maximized)
    }

    @Test
    fun maximizedFrameClipsButtonsAtCanvasEdges() {
        val result = captionSafeArea(intArrayOf(144, 420, -8, 620, 37, 600, 440, 1))!!
        assertEquals(IntRect(420, 0, 600, 37), result.buttonsPx)
        assertEquals(180, result.rightPx)
        assertEquals(37, result.topPx)
    }

    @Test
    fun invalidHiddenOrNonOverlappingMeasurementIsNotInvented() {
        for (measurement in listOf(
            intArrayOf(),
            intArrayOf(0, 100, 0, 150, 30, 160, 200, 0),
            intArrayOf(96, 0, 0, 0, 0, 0, 0, 0),
            intArrayOf(96, 500, -40, 600, -1, 620, 200, 0),
            intArrayOf(96, 500, 0, 600, 30, 480, 200, 0),
        )) {
            assertNull(captionSafeArea(measurement))
        }
    }
}
