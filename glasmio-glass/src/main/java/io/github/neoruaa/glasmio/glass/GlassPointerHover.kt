package io.github.neoruaa.glasmio.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize

/**
 * Observe real mouse movement without consuming input. The listener may live on the
 * stationary hit target when it is not the node that draws the glass.
 */
@Composable
fun Modifier.observeGlassMouseHover(
    enabled: Boolean,
    keepOnMousePress: Boolean = false,
    onPositionChanged: (Offset?, IntSize) -> Unit,
): Modifier {
    val observer = rememberUpdatedState(onPositionChanged)
    if (!enabled) return this
    return pointerInput(keepOnMousePress) {
        var position: Offset? = null
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val next = when (event.type) {
                        PointerEventType.Exit -> null
                        PointerEventType.Press, PointerEventType.Enter,
                        PointerEventType.Move, PointerEventType.Release -> {
                            if (event.type == PointerEventType.Press && !keepOnMousePress) null
                            else event.changes.firstOrNull {
                                it.type == PointerType.Mouse && (keepOnMousePress || !it.pressed) &&
                                    it.position.x >= 0f && it.position.x < size.width &&
                                    it.position.y >= 0f && it.position.y < size.height
                            }?.position
                        }
                        else -> continue
                    }
                    if (position != next) {
                        position = next
                        observer.value(next, size)
                    }
                }
            }
        } finally {
            observer.value(null, IntSize.Zero)
        }
    }
}

/** A local draw-only coat; it is not registered as another backdrop source. */
fun Modifier.glassMouseHoverCoat(
    shape: Shape,
    isDark: Boolean,
    visible: () -> Boolean,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val coat = if (isDark) Color.White.copy(alpha = .09f) else Color.Black.copy(alpha = .055f)
    onDrawBehind { if (visible()) drawOutline(outline, coat) }
}

@Composable
fun Modifier.glassMouseHover(
    shape: Shape,
    isDark: Boolean,
    enabled: Boolean,
    suppressed: () -> Boolean = { false },
): Modifier {
    if (!enabled) return this
    val hovered = remember { mutableStateOf(false) }
    return observeGlassMouseHover(enabled) { position, _ -> hovered.value = position != null }
        .glassMouseHoverCoat(shape, isDark) { hovered.value && !suppressed() }
}
