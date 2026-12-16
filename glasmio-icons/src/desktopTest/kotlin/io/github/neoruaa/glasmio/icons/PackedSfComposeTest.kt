package io.github.neoruaa.glasmio.icons

import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PackedSfComposeTest {
    @Test
    fun everyPackedPublicNameDecodesFromRealShards() {
        val names = requireNotNull(javaClass.getResourceAsStream("/glasmio/sfcompose/names.sfc")).use {
            GZIPInputStream(it).bufferedReader().readLines().map { line -> line.substringBefore('\t') }
        }
        assertTrue(names.size > 40)
        for (name in names) {
            for (weight in listOf(400, 550)) {
                val glyph = loadPackedSfComposeGlyph(GlyphKey(name, weight, "large", Locale.US, false))
                assertNotNull(glyph, "$name @ $weight")
                assertTrue(glyph.bounds.width > 0f && glyph.bounds.height > 0f, name)
            }
        }
    }

    @Test
    fun optionalPrivateShardUsesThePinnedHomePairWithoutPublicSubstitution() {
        val data = javaClass.getResourceAsStream("/glasmio/sfcompose-private/names.sfc") ?: return
        val names = data.use { GZIPInputStream(it).bufferedReader().readLines() }
        assertTrue(names.toSet() == setOf("home", "home.fill"))
        fun glyph(name: String) = assertNotNull(
            loadPackedSfComposeGlyph(GlyphKey(name, 400, "large", Locale.US, false)),
        )
        val home = glyph("private:home")
        val selected = glyph("private:home.fill")
        assertTrue(!Path.combine(PathOperation.Xor, home.outline, selected.outline).isEmpty)
    }
}
