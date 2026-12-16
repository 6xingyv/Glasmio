package io.github.neoruaa.glasmio.icons

import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopIconsTest {
    @Test fun catalogAndTypedFallbacksAgree() {
        for (symbol in SfSymbol.entries) {
            assertEquals(symbol.codePoint.takeIf { it >= 0 }, SfSymbolCatalog.codePointOrNull(symbol.systemName))
            assertTrue(MaterialGlasmioIconResolver.resolve(symbol.systemName).root.size > 0)
        }
        assertNull(SfSymbolCatalog.codePointOrNull("no.such.glasmio.symbol"))
        assertTrue(MaterialGlasmioIconResolver.resolve("arrow.backward").autoMirror)
    }

    @Test fun hostFontOutlineHasRealBoundsAndDoesNotTakeOwnership() {
        val manager = FontMgr.default
        val face = assertNotNull((0 until manager.familiesCount).firstNotNullOfOrNull { index ->
            val candidate = manager.matchFamilyStyle(manager.getFamilyName(index), FontStyle.NORMAL)
            if (candidate == null || candidate.getUTF32Glyph('A'.code).toInt() != 0) candidate
            else { candidate.close(); null }
        }, "Install a desktop font with Latin glyphs")
        face.use {
            val glyph = assertNotNull(symbolOutline(face, 'A'.code, 500, 24f, "'ss16' 1"))
            assertFalse(glyph.getBounds().isEmpty)
            assertNull(symbolOutline(face, 0x110000, 500, 24f, ""))
            assertFalse(face.isClosed)
        }
    }

    @Test fun listeningAssetsAreRealClasspathResources() {
        for (name in listOf("adaptive_audio", "listening_anc", "listening_off", "listening_transparency")) {
            assertNotNull(javaClass.getResourceAsStream("/glasmio_$name.png")).use {
                assertTrue(it.readNBytes(4).contentEquals(byteArrayOf(-119, 80, 78, 71)))
            }
        }
    }
}
