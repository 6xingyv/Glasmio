/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.github.neoruaa.glasmio.window

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacWindowMaterialTest {
    @Test
    fun onlyNativeVibrancyRequestsTheAppKitBridge() {
        assertNull(macWindowMaterialSupport(WindowMaterial.Vibrancy))
        assertEquals(WindowMaterialStatus.Disabled, macWindowMaterialSupport(WindowMaterial.None))
        assertEquals(WindowMaterialStatus.Unsupported, macWindowMaterialSupport(WindowMaterial.Mica))
        assertEquals(WindowMaterialStatus.Unsupported, macWindowMaterialSupport(WindowMaterial.Acrylic))
    }
}
