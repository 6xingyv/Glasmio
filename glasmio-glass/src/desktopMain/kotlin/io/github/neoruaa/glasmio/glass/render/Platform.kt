// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render

import io.github.neoruaa.glasmio.core.supportsLiquidGlassShaders

fun isRenderEffectSupported(): Boolean = true

fun isRuntimeShaderSupported(): Boolean = supportsLiquidGlassShaders()
