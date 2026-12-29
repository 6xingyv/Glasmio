/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Opts a known, simple selector into a smaller owned child on Windows.
 * Other hosts and ordinary menus ignore it.
 */
val LocalGlasmioPreferCompactOwnedSelector = staticCompositionLocalOf { false }
