// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.scaffold

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Physical client-space exclusions for toolbar controls. Page/background bounds stay full. */
@Immutable
data class GlasmioDesktopCaptionContentInsets(
    val left: Dp = 0.dp,
    val right: Dp = 0.dp,
    val bottom: Dp = 0.dp,
    val onControlBounds: ((Any, Rect?) -> Unit)? = null,
)

val LocalGlasmioDesktopCaptionContentInsets =
    staticCompositionLocalOf { GlasmioDesktopCaptionContentInsets() }

/** True only when the host has an active, visible OS backdrop behind the sidebar. */
val LocalGlasmioDesktopNativeSidebarMaterial = staticCompositionLocalOf { false }

/** Lets a route include private window optics in the sidebar's actual glass face. */
val LocalGlasmioSidebarSamplesPrivateWindowOptics = staticCompositionLocalOf { false }

@Composable
internal fun glasmioDesktopCaptionControl(): Modifier {
    val publish = LocalGlasmioDesktopCaptionContentInsets.current.onControlBounds ?: return Modifier
    val key = remember { Any() }
    DisposableEffect(publish, key) { onDispose { publish(key, null) } }
    return Modifier.onGloballyPositioned { publish(key, it.boundsInRoot()) }
}
