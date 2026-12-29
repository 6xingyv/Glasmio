package io.github.neoruaa.glasmio.window

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WindowsHostAcrylicTest {
    private class Attributes : DwmAttributes {
        val data = mutableMapOf(DWM_BACKDROP_TYPE to 3, DWM_USE_HOST_BACKDROP to 0)
        val writes = mutableListOf<Pair<Int, Int>>()
        var reject: Int? = null
        var setOnlyHost = false
        override fun read(attribute: Int): Int? =
            if (setOnlyHost && attribute == DWM_USE_HOST_BACKDROP) null else data[attribute]
        override fun write(attribute: Int, value: Int): Boolean {
            writes += attribute to value
            if (attribute == reject) return false
            data[attribute] = value
            return true
        }
    }

    @Test fun perWindowHostTakesOverStockMaterialAndRestoresOnce() {
        val attributes = Attributes()
        val lease = assertNotNull(HostBackdropLease.acquire(attributes))
        assertEquals(mapOf(DWM_BACKDROP_TYPE to 1, DWM_USE_HOST_BACKDROP to 1), attributes.data)
        lease.restore()
        lease.restore()
        assertEquals(
            listOf(DWM_BACKDROP_TYPE to 1, DWM_USE_HOST_BACKDROP to 1,
                DWM_USE_HOST_BACKDROP to 0, DWM_BACKDROP_TYPE to 3),
            attributes.writes,
        )
    }

    @Test fun failedHostFlagRestoresStockMaterial() {
        val attributes = Attributes().apply { reject = DWM_USE_HOST_BACKDROP }
        assertNull(HostBackdropLease.acquire(attributes))
        assertEquals(mapOf(DWM_BACKDROP_TYPE to 3, DWM_USE_HOST_BACKDROP to 0), attributes.data)
    }

    @Test fun documentedSetOnlyHostFlagIsRestoredToDefaultOnOwnedWindow() {
        val attributes = Attributes().apply { setOnlyHost = true }
        val lease = assertNotNull(HostBackdropLease.acquire(attributes))
        assertEquals(1, attributes.data[DWM_USE_HOST_BACKDROP])
        lease.restore()
        assertEquals(mapOf(DWM_BACKDROP_TYPE to 3, DWM_USE_HOST_BACKDROP to 0), attributes.data)
    }

    @Test fun unreadableStockMaterialDoesNotMutateWindow() {
        val attributes = Attributes().apply { data.remove(DWM_BACKDROP_TYPE) }
        assertNull(HostBackdropLease.acquire(attributes))
        assertEquals(emptyList(), attributes.writes)
    }

    @Test fun restoreDoesNotReplaceAnExternallyChangedStockMaterial() {
        val attributes = Attributes()
        val lease = assertNotNull(HostBackdropLease.acquire(attributes))
        attributes.data[DWM_BACKDROP_TYPE] = 2
        lease.restore()
        assertEquals(mapOf(DWM_BACKDROP_TYPE to 2, DWM_USE_HOST_BACKDROP to 0), attributes.data)
    }
}
