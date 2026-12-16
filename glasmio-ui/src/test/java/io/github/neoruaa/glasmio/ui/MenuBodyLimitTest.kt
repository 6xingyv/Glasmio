package io.github.neoruaa.glasmio.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class MenuBodyLimitTest {
    @Test fun menuFitsItsSafeViewportAndRespectsBellCaps() {
        val density = Density(2f)
        assertEquals(DpSize(320.dp, 480.dp), density.menuBodySize(360.dp, 600.dp, IntSize(1080, 2200)))
        assertEquals(DpSize(140.dp, 200.dp), density.menuBodySize(360.dp, 600.dp, IntSize(280, 400)))
        assertEquals(DpSize(100.dp, 80.dp), density.menuBodySize(100.dp, 80.dp, IntSize(280, 400)))
        assertEquals(DpSize(0.5.dp, 0.5.dp), density.menuBodySize(0.dp, 0.dp, IntSize.Zero))
    }
}
