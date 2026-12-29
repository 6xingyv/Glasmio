package io.github.neoruaa.glasmio.window

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsWindowMaterialTest {
    private class Fake : DwmAttributes {
        val values = mutableMapOf(DWM_BACKDROP_TYPE to 1, DWM_IMMERSIVE_DARK_MODE to 0)
        val writes = mutableListOf<Pair<Int, Int>>()
        var reject: Int? = null
        override fun read(attribute: Int) = values[attribute]
        override fun write(attribute: Int, value: Int): Boolean {
            writes += attribute to value
            if (attribute == reject) return false
            values[attribute] = value
            return true
        }
    }

    @Test fun windows10AttributeMissingDoesNotChangeTheme() {
        val api = Fake().apply { values.remove(DWM_BACKDROP_TYPE) }
        assertEquals(WindowMaterialStatus.Unsupported, installDwmAttributes(WindowMaterial.Mica, true, { true }, api).status)
        assertEquals(emptyList(), api.writes)
    }

    @Test fun materialSelectionAndDisposeRestorePriorAttributes() {
        for ((material, expected) in listOf(WindowMaterial.Mica to 2, WindowMaterial.Acrylic to 3)) {
            val api = Fake()
            val installation = installDwmAttributes(material, true, { true }, api)
            assertEquals(WindowMaterialStatus.AppliedCompositorOnly, installation.status)
            assertEquals(expected, api.values[DWM_BACKDROP_TYPE])
            assertEquals(1, api.values[DWM_IMMERSIVE_DARK_MODE])
            installation.dispose()
            installation.dispose()
            assertEquals(listOf(DWM_IMMERSIVE_DARK_MODE to 1, DWM_BACKDROP_TYPE to expected,
                DWM_BACKDROP_TYPE to 1, DWM_IMMERSIVE_DARK_MODE to 0), api.writes)
        }
    }

    @Test fun failedBackdropRollsBackDarkMode() {
        val api = Fake().apply { reject = DWM_BACKDROP_TYPE }
        assertEquals(WindowMaterialStatus.Failed, installDwmAttributes(WindowMaterial.Mica, true, { true }, api).status)
        assertEquals(mapOf(DWM_BACKDROP_TYPE to 1, DWM_IMMERSIVE_DARK_MODE to 0), api.values)
    }

    @Test fun neverWritesUnsupportedDarkAttribute() {
        val api = Fake().apply { values.remove(DWM_IMMERSIVE_DARK_MODE) }
        val installation = installDwmAttributes(WindowMaterial.Acrylic, true, { true }, api)
        assertEquals(WindowMaterialStatus.AppliedCompositorOnly, installation.status)
        installation.dispose()
        assertEquals(listOf(DWM_BACKDROP_TYPE to 3, DWM_BACKDROP_TYPE to 1), api.writes)
    }

    @Test fun disposalDoesNotTouchReplacedPeerOrAnotherBackdrop() {
        val api = Fake()
        var currentPeer = true
        val installation = installDwmAttributes(WindowMaterial.Mica, true, { currentPeer }, api)
        currentPeer = false
        installation.dispose()
        assertEquals(2, api.writes.size)
        currentPeer = true
        api.values[DWM_BACKDROP_TYPE] = 3
        installation.dispose()
        assertEquals(3, api.values[DWM_BACKDROP_TYPE])
        assertEquals(0, api.values[DWM_IMMERSIVE_DARK_MODE])
    }
}
