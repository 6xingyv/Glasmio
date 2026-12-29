// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.icons

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path

/** A subtree can use the Medium optical master without changing icon slots or weights. */
val LocalSfComposeMediumSymbols = staticCompositionLocalOf { false }

@Composable
internal fun sfComposeOpticalFeatures(features: String): String =
    if (LocalSfComposeMediumSymbols.current && (features == "'ss15' 1" || features == "'ss16' 1")) ""
    else features

/** Static monochrome outline and its native typographic metrics in font units. */
class SfComposeOutlineMetrics internal constructor(
    val outline: Path,
    val unitsPerEm: Float,
    val advance: Float,
    /** Metric centre in the outline's coordinate space (positive y down). */
    val metricCenter: Offset,
)
