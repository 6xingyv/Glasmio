package io.github.neoruaa.glasmio.scaffold

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavEntry
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.neoruaa.glasmio.scaffold.navigation.GlasmioNavDisplay
import io.github.neoruaa.glasmio.scaffold.navigation.GlasmioNavHeaderMotion
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBarStyle
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopScaffoldTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun sidebarMorphRetainsClippedTabLayer() {
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 100, height = 60, density = Density(1f)) {
                val source = rememberGraphicsLayer()
                val endpoint = IntSize(80, 40)
                Box(Modifier.fillMaxSize().background(Color.Blue).drawWithContent {
                    source.record(size = endpoint) { drawRect(Color.Red) }
                    drawContent()
                }) {
                    TabSidebarContentPreview(
                        layer = { source }, endpointSize = { endpoint },
                        bounds = { Rect(10f, 10f, 90f, 50f) }, cornerRadius = { 6f }, progress = { 1f },
                    )
                }
            }
            try {
                scene.render(0L).use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        assertEquals(Color.Red.toArgb(), bitmap.getColor(50, 30))
                        assertEquals(Color.Blue.toArgb(), bitmap.getColor(5, 30))
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun desktopScrollPositionLabelsMatchTheAndroidLocales() {
        assertEquals("Scroll position", desktopScrollPositionLabel("en-US"))
        assertEquals("滚动位置", desktopScrollPositionLabel("zh-Hant-TW"))
        assertEquals("Scroll position", desktopScrollPositionLabel("de-DE"))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun desktopClientWidthDrivesLayoutAndBackReturnsToPreviousScene() {
        SwingUtilities.invokeAndWait {
            val backStack = mutableStateListOf("library", "album")
            val overlayOpen = mutableStateOf(true)
            val lifecycleOwner = object : LifecycleOwner {
                override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)
            }
            lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED
            val dispatcher = NavigationEventDispatcher()
            val input = DirectNavigationEventInput()
            dispatcher.addInput(input)
            val dispatcherOwner = object : NavigationEventDispatcherOwner {
                override val navigationEventDispatcher = dispatcher
            }
            val motion = GlasmioNavHeaderMotion(backStack.last())
            var currentLayout: GlasmioNavigationLayout? = null
            val scene = ImageComposeScene(
                width = 800, height = 640, density = Density(1f),
                coroutineContext = Dispatchers.Main.immediate,
            ) {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides lifecycleOwner,
                    LocalNavigationEventDispatcherOwner provides dispatcherOwner,
                ) {
                    val layout = glasmioNavigationLayout()
                    SideEffect { currentLayout = layout }
                    GlasmioAdaptiveNavigationScaffold(
                        state = rememberGlasmioAdaptiveNavigationState(),
                        sidebar = {},
                    ) {
                        GlasmioNavDisplay(backStack = backStack, motion = motion) { key ->
                            NavEntry(key) {
                                Box(Modifier.fillMaxSize().background(
                                    if (key == "library") Color.Blue else Color.Red,
                                ))
                            }
                        }
                        DesktopScaffoldBackHandler(enabled = overlayOpen.value) { overlayOpen.value = false }
                    }
                }
            }
            try {
                scene.render(0L).use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        assertEquals(Color.Red.toArgb(), bitmap.getColor(400, 320))
                    }
                }
                assertEquals(GlasmioNavigationLayout.TopTabs, currentLayout)
                input.backCompleted()
                assertEquals(false, overlayOpen.value)
                assertEquals(listOf("library", "album"), backStack.toList())
                scene.render(16_666_667L).close()
                input.backCompleted()
                assertEquals(listOf("library"), backStack.toList())
                repeat(55) { frame ->
                    scene.render((frame + 2L) * 16_666_667).use { image ->
                        if (frame == 54) Bitmap.makeFromImage(image).use { bitmap ->
                            assertEquals(Color.Blue.toArgb(), bitmap.getColor(400, 320))
                        }
                    }
                }
            } finally {
                scene.close()
                dispatcher.dispose()
                lifecycleOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }
    }
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun shortLandscapeDesktopDoesNotReserveAnAndroidStatusBarGap() {
        SwingUtilities.invokeAndWait {
            var headerTop = -1
            var barStyle: GlasmioNavigationBarStyle? = null
            val scene = ImageComposeScene(
                width = 720, height = 480, density = Density(1f),
                coroutineContext = Dispatchers.Main.immediate,
            ) {
                GlasmioAdaptiveNavigationScaffold(
                    state = rememberGlasmioAdaptiveNavigationState(),
                    sidebar = {},
                    hideStatusBarInHorizontalLayout = true,
                ) {
                    val style = glasmioNavigationBarStyle()
                    val inset = WindowInsets.glasmioPageHeaderInsets.getTop(LocalDensity.current)
                    SideEffect {
                        barStyle = style
                        headerTop = inset
                    }
                }
            }
            try {
                scene.render().close()
                assertEquals(GlasmioNavigationBarStyle.Horizontal, barStyle)
                assertEquals(0, headerTop)
            } finally {
                scene.close()
            }
        }
    }
}
