package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.LocalGlassColors

@Composable
private fun Modifier.desktopControlKeys(
    enabled: Boolean,
    action: (KeyEvent) -> Boolean,
): Modifier {
    if (!enabled) return this
    val focused = remember { mutableStateOf(false) }
    val accent = LocalGlassColors.current.accent
    return onFocusChanged { focused.value = it.isFocused }
        .onKeyEvent(action)
        .focusable()
        .drawWithContent {
            drawContent()
            if (focused.value) drawRoundRect(accent, cornerRadius = CornerRadius(size.height / 2), style = Stroke(2.dp.toPx()))
        }
}

@Composable
internal fun Modifier.desktopSwitchKeys(enabled: Boolean, toggle: () -> Unit): Modifier =
    desktopControlKeys(enabled) { event ->
        if (event.key == Key.Spacebar || event.key == Key.Enter || event.key == Key.NumPadEnter) {
            if (event.type == KeyEventType.KeyUp) toggle()
            true
        } else false
    }

internal fun desktopSliderTarget(
    key: Key,
    rtl: Boolean,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
): Float? {
    val step = (range.endInclusive - range.start) / 20f
    return when (key) {
        Key.MoveHome -> range.start
        Key.MoveEnd -> range.endInclusive
        Key.DirectionLeft -> value + if (rtl) step else -step
        Key.DirectionRight -> value + if (rtl) -step else step
        Key.DirectionDown -> value - step
        Key.DirectionUp -> value + step
        else -> return null
    }.coerceIn(range)
}

@Composable
internal fun Modifier.desktopSliderKeys(
    enabled: Boolean,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    update: (Float) -> Unit,
): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return desktopControlKeys(enabled) { event ->
        val next = desktopSliderTarget(event.key, rtl, value, range) ?: return@desktopControlKeys false
        if (next != value && event.type == KeyEventType.KeyDown) update(next)
        true
    }
}
