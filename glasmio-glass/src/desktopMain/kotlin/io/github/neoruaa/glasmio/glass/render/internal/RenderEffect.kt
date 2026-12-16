// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render.internal

import androidx.compose.ui.graphics.skiaImageFilter

import org.jetbrains.skia.ImageFilter
import io.github.neoruaa.glasmio.glass.render.skiaEffect

import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.asComposeRenderEffect
import io.github.neoruaa.glasmio.glass.render.RuntimeShader
import io.github.neoruaa.glasmio.glass.render.asSkiaProgram

internal fun RenderEffect?.chain(other: RenderEffect): RenderEffect {
    return if (this != null) {
        ImageFilter.makeCompose(
            other.skiaImageFilter,
            this.skiaImageFilter
        ).asComposeRenderEffect()
    } else {
        other
    }
}

internal fun RuntimeShaderEffect(
    runtimeShader: RuntimeShader,
    uniformShaderName: String
): RenderEffect {
    return skiaEffect(
        runtimeShader.asSkiaProgram(),
        uniformShaderName
    ).asComposeRenderEffect()
}

internal fun ColorFilterEffect(
    renderEffect: RenderEffect?,
    colorFilter: ColorFilter
): RenderEffect {
    return ImageFilter.makeColorFilter(colorFilter.asSkiaColorFilter(),
        renderEffect?.skiaImageFilter, null).asComposeRenderEffect()
}
