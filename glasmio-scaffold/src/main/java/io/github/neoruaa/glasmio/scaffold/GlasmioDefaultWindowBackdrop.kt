// SPDX-License-Identifier: Apache-2.0
package io.github.neoruaa.glasmio.scaffold

import androidx.compose.runtime.staticCompositionLocalOf

/** Desktop host supplies a system material in lieu of the navigation's default base fill. */
val LocalGlasmioDefaultWindowBackdrop = staticCompositionLocalOf { false }
