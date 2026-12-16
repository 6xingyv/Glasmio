@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.github.neoruaa.glasmio.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopStudioTest {
    @Test
    fun studioRendersAndTogglesDarkMode() {
        val scene = ImageComposeScene(width = 844, height = 692, density = Density(1f), layoutDirection = LayoutDirection.Ltr) { Studio() }
        var nanos = 0L
        fun render() = repeat(3) {
            nanos += 16_666_667L
            scene.render(nanos).close()
        }
        fun scan(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::scan)
        fun darkSwitch() = scene.semanticsOwners.flatMap { scan(it.unmergedRootSemanticsNode) }.single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Dark mode") == true &&
                SemanticsProperties.ToggleableState in it.config
        }
        try {
            render()
            assertEquals(ToggleableState.Off, darkSwitch().config[SemanticsProperties.ToggleableState])
            val center = darkSwitch().boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Move, center, type = PointerType.Mouse)
            render()
            for (event in listOf(PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(event, center, type = PointerType.Mouse, button = PointerButton.Primary)
                render()
            }
            assertEquals(ToggleableState.On, darkSwitch().config[SemanticsProperties.ToggleableState])
        } finally {
            scene.close()
        }
    }
}
