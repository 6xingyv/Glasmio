/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.createAnimatedBlurComposeRenderEffect
import kotlinx.coroutines.currentCoroutineContext

internal fun toolbarPresenceScale(p: Float, reduced: Boolean) = if (reduced) 1f else 1.2f - .2f * p.coerceIn(0f, 1f)
internal fun toolbarGlyphScale(p: Float, reduced: Boolean) = if (reduced) 1f else .2f + .8f * p
internal fun toolbarGlyphBlur(p: Float, reduced: Boolean) = if (reduced) 0.dp else 10.dp * (1f - p).coerceIn(0f, 1f)

/** The toolbar presence and glyph transition, without the header-specific width/position tracks. */
class GlasmioToolbarVisibility internal constructor() {
    internal val track = HeaderTrack(0f)
    internal var reduced by mutableStateOf(false)
    val drawn get() = track.value != 0f
    val visible get() = track.value > .01f

    fun surface(): Modifier = Modifier.graphicsLayer {
        alpha = track.value.coerceIn(0f, 1f)
        scaleX = toolbarPresenceScale(track.value, reduced)
        scaleY = scaleX
        outsets = LayerOutsets(64.dp, 64.dp, 64.dp, 64.dp)
    }

    fun foreground(): Modifier = Modifier.graphicsLayer {
        alpha = track.value.coerceIn(0f, 1f)
        scaleX = toolbarGlyphScale(track.value, reduced)
        scaleY = scaleX
        val blur = toolbarGlyphBlur(track.value, reduced).toPx()
        outsets = if (blur > .01f) LayerOutsets(32.dp, 32.dp, 32.dp, 32.dp)
            else LayerOutsets(0.dp, 0.dp, 0.dp, 0.dp)
        renderEffect = if (blur > .01f) createAnimatedBlurComposeRenderEffect(blur) else null
    }
}

@Composable
fun rememberGlasmioToolbarVisibility(visible: Boolean): GlasmioToolbarVisibility {
    val motion = remember { GlasmioToolbarVisibility() }
    LaunchedEffect(motion, visible) {
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        motion.reduced = scale == 0f
        val target = if (visible) 1f else 0f
        val track = motion.track
        if (scale == 0f) track.snap(target)
        else {
            track.target = target
            var previous = 0L
            while (!track.settled) withFrameNanos { now ->
                val dt = if (previous == 0L) 0f else ((now - previous) / 1e9f / scale).coerceIn(0f, 1f)
                previous = now
                track.advance(dt)
            }
        }
    }
    return motion
}
