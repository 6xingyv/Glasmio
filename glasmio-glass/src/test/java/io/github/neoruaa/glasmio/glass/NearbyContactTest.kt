package io.github.neoruaa.glasmio.glass

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbyContactTest {
    private fun box(left: Float, top: Float = 0f) = Rect(left, top, left + 8f, top + 8f)

    @Test fun detachedButtonsKeepTheirOwnMaterial() {
        assertEquals(emptyList<Int>(), nearbyContactIndices(listOf(listOf(box(0f)), listOf(box(18f))), 4f))
        assertEquals(emptyList<Int>(), nearbyContactIndices(listOf(emptyList(), listOf(box(1f))), 4f))
    }

    @Test fun transitiveContactsExcludeTheDetachedButtonAndRespectVisualOrder() {
        val boxes = listOf(24f, 0f, 12f, 74f).map { listOf(box(it)) }
        assertEquals(listOf(1, 2, 0), nearbyContactIndices(boxes, 4f))
    }

    @Test fun toolbarOwnsEveryCapsuleButOnlyOnce() {
        val boxes = listOf(listOf(box(0f), box(10f)), listOf(box(20f)), listOf(box(28f, 13f)))
        assertEquals(listOf(0, 1), nearbyContactIndices(boxes, 4f))
    }
}
