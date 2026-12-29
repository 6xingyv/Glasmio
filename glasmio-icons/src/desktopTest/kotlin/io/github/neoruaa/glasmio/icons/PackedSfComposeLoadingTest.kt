// SPDX-License-Identifier: Apache-2.0
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package io.github.neoruaa.glasmio.icons

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackedSfComposeLoadingTest {
    @Test
    fun coldAndChangedPackedRequestsDoNotShowFallbackOrPreviousOutline() {
        val name = mutableStateOf<String?>(null)
        var substitutions = 0
        val resolver = GlasmioIconResolver {
            substitutions++
            MaterialGlasmioIconResolver.resolve(it)
        }
        val scene = ImageComposeScene(48, 48, Density(1f), LayoutDirection.Ltr) {
            CompositionLocalProvider(LocalGlasmioIconResolver provides resolver) {
                name.value?.let { SfIcon(it, it, tint = Color.Black, size = 28.dp, weight = FontWeight(527)) }
            }
        }
        var time = 0L
        fun frame(): ByteArray {
            time += 16_666_667L
            return scene.render(time).use { image ->
                checkNotNull(image.encodeToData()).use { it.bytes }
            }
        }
        fun awaitInk(blank: ByteArray): ByteArray {
            repeat(160) {
                val image = frame()
                if (!image.contentEquals(blank)) return image
                Thread.sleep(15)
            }
            error("Packed symbol did not render: " + name.value)
        }
        try {
            val blank = frame()
            name.value = "xmark"
            val close = awaitInk(blank)
            assertEquals(0, substitutions)
            name.value = "chevron.down"
            assertFalse(frame().contentEquals(close), "The new request still showed the previous glyph")
            assertFalse(awaitInk(blank).contentEquals(close))
            assertEquals(0, substitutions)
        } finally {
            scene.close()
        }
    }

    @Test
    fun trulyAbsentNameUsesConfiguredResolverAfterLookup() {
        val name = "glasmio.test.nonexistent"
        var resolved = false
        val resolver = GlasmioIconResolver { requested ->
            assertEquals(name, requested)
            resolved = true
            MaterialGlasmioIconResolver.resolve("magnifyingglass")
        }
        val scene = ImageComposeScene(48, 48, Density(1f), LayoutDirection.Ltr) {
            CompositionLocalProvider(LocalGlasmioIconResolver provides resolver) {
                SfIcon(name, null, tint = Color.Black)
            }
        }
        try {
            repeat(160) {
                scene.render(it * 16_666_667L).close()
                if (resolved) return
                Thread.sleep(15)
            }
            assertTrue(resolved, "An actual missing entry must still use the configured fallback")
        } finally {
            scene.close()
        }
    }
}
