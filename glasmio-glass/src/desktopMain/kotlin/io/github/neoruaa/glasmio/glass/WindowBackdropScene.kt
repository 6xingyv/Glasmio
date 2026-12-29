package io.github.neoruaa.glasmio.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberBoundedLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCombinedBackdrop

private val LocalSceneUnderlay = compositionLocalOf<Backdrop?> { null }

/** A named application plane. Its glass sees all preceding planes, never itself or higher planes. */
class WindowSceneLayer(
    val key: Any,
    val content: @Composable BoxScope.() -> Unit,
)

/**
 * Back-to-front application scene for layered glass in one window. Every plane shares the
 * same window-space bounds. Compose placement, transforms and clips inside a plane are
 * retained by its GraphicsLayer; consumers map the sources into their own coordinates.
 *
 * Planes use the list order, not a cross-plane zIndex. Put independently overlapping
 * glass into different planes (e.g. page, floating card, chrome, transient popup). The
 * last [foreground] does not allocate a source layer; it receives the complete app scene
 * through the glass/blur composition locals and as an explicit argument. [baseBackdrop]
 * is an optional caller-owned source below the planes, never the OS-composited pixels.
 *
 * Nested scenes inherit only their parent's lower layers. Additional ordinary siblings in
 * the same plane are not sampled: promote those siblings to an earlier plane if needed.
 */
@Composable
fun GlasmioWindowBackdropScene(
    layers: List<WindowSceneLayer>,
    modifier: Modifier = Modifier.fillMaxSize(),
    baseBackdrop: Backdrop? = null,
    foreground: @Composable BoxScope.(Backdrop) -> Unit = {},
) {
    require(layers.distinctBy { it.key }.size == layers.size) { "Window scene layer keys must be unique" }
    val base = baseBackdrop ?: LocalSceneUnderlay.current ?: emptyBackdrop()
    Box(modifier) {
        var lower = base
        for (plane in layers) key(plane.key) {
            val source = rememberBoundedLayerBackdrop()
            val backdrop = lower
            // A statically retained layer is reused when Compose has no changed draw
            // inputs. Do not take an image snapshot or execute layer content twice.
            CompositionLocalProvider(
                LocalSceneUnderlay provides backdrop,
                LocalGlassBackdrop provides backdrop,
                LocalBlurBackdrop provides backdrop,
                LocalControlLensHostBackdrop provides backdrop,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .layerBackdrop(source, reuseContent = true)
                        .trackBackdropPosition(source),
                    content = plane.content,
                )
            }
            lower = rememberCombinedBackdrop(backdrop, source)
        }
        CompositionLocalProvider(
            LocalSceneUnderlay provides lower,
            LocalGlassBackdrop provides lower,
            LocalBlurBackdrop provides lower,
            LocalControlLensHostBackdrop provides lower,
        ) {
            foreground(lower)
        }
    }
}
