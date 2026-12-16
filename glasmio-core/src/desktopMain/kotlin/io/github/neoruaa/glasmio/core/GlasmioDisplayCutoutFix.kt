// Desktop adaptation: Compose for JVM; Android implementation remains in src/main.
// Copyright 2026, Glasmio contributors
// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.core

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Desktop windows already receive the host's content bounds; no Android View insets to repair. */
@Composable
fun ProvideGlasmioDisplayCutoutFix() = Unit

val LocalGlasmioDisplayCutoutFixEnabled = staticCompositionLocalOf { false }
