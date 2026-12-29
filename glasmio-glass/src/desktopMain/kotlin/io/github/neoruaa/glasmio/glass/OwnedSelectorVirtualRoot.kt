/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.glass

import androidx.annotation.RestrictTo
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.LayoutCoordinates

/** The owned peer may be smaller than the original viewport used for optical sampling. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
val LocalOwnedSelectorVirtualRoot = staticCompositionLocalOf<(() -> LayoutCoordinates?)?> { null }

/** Set only in the Windows-owned selector, whether the compact geometry passed or fell back. */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
val LocalWindowsOwnedPlainSelector = staticCompositionLocalOf { false }
