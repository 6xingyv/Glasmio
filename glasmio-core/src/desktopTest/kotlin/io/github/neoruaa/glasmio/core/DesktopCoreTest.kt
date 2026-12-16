package io.github.neoruaa.glasmio.core

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopCoreTest {
    @Test fun shaderSupportAndAccessibilityPolicy() {
        assertTrue(supportsLiquidGlassShaders(), "The included Skia runtime should compile SkSL")
        assertTrue(GlassAppearance().usesRefraction)
        val opaque = GlassAppearance(reduceTransparency = true)
        assertFalse(opaque.usesBackdrop)
        assertFalse(opaque.usesRefraction)
        assertFalse(GlassAppearance(liquidGlassEnabled = false).usesRefraction)
        assertEquals(0.5f, GlassAppearance(glassDiffusion = Float.NaN).resolvedGlassDiffusion)
        assertEquals(1f, GlassAppearance(glassDiffusion = 1.5f).resolvedGlassDiffusion)
    }

    @Test fun continuousCornersHaveFiniteNonEmptyOutlinesInBothDirections() {
        val shape = GlasmioShapes().large
        for (direction in LayoutDirection.entries) {
            val bounds = shape.createOutline(Size(280f, 52f), direction, Density(1.5f)).bounds
            assertFalse(bounds.isEmpty)
            assertTrue(bounds.isFinite)
            assertEquals(280f, bounds.width, 0.01f)
            assertEquals(52f, bounds.height, 0.01f)
        }
    }
}
