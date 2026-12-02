package io.github.neoruaa.glasmio.scaffold

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.progressiveBlurBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCombinedBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop

/**
 * Measures caller-owned bars and supplies their occupied space to the body.
 * Apply [content]'s padding once, for example with [GlasmioListPage].
 */
@Composable
fun GlasmioScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = WindowInsets.glasmioPageSafeDrawing,
    containerColor: Color = LocalGlassColors.current.groupedBackground,
    edgeBlur: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val blur = edgeBlur && LocalGlassAppearance.current.usesBackdrop
    if (!blur) {
        Scaffold(
            modifier = modifier,
            topBar = topBar,
            bottomBar = bottomBar,
            contentWindowInsets = contentWindowInsets,
            containerColor = containerColor,
            contentColor = LocalGlassColors.current.content,
            content = content,
        )
        return
    }

    val body = rememberLayerBackdrop()
    val backdrop = rememberCombinedBackdrop(LocalGlassBackdrop.current, body)
    Scaffold(
        modifier = modifier,
        topBar = { ScaffoldEdgeBar(backdrop, bottomEdge = false, content = topBar) },
        bottomBar = { ScaffoldEdgeBar(backdrop, bottomEdge = true, content = bottomBar) },
        contentWindowInsets = contentWindowInsets,
        containerColor = containerColor,
        contentColor = LocalGlassColors.current.content,
    ) { padding ->
        Box(Modifier.fillMaxSize().layerBackdrop(body, reuseContent = true).trackBackdropPosition(body)) {
            content(padding)
        }
    }
}

@Composable
private fun ScaffoldEdgeBar(
    backdrop: Backdrop,
    bottomEdge: Boolean,
    content: @Composable () -> Unit,
) {
    Box {
        Box(
            Modifier.matchParentSize()
                .progressiveBlurBackdrop(backdrop, active = true, alpha = { 1f }, bottomEdge = bottomEdge),
        )
        GlasmioBackdropProvider(backdrop) { content() }
    }
}

/** A lazy body for [GlasmioScaffold], including bounce for empty or short content. */
@Composable
fun GlasmioListPage(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    GlasmioOverscrollHost(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().consumeWindowInsets(contentPadding),
            state = state,
            contentPadding = contentPadding,
            content = content,
        )
    }
}
