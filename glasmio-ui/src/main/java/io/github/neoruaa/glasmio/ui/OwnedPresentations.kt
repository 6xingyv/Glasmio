/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

@Composable
internal fun GlasmioPlatformPopup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: (() -> Unit)?,
    properties: PopupProperties,
    content: @Composable () -> Unit,
) = Popup(popupPositionProvider, onDismissRequest, properties, content)
