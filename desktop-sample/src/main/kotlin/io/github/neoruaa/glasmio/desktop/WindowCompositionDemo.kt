package io.github.neoruaa.glasmio.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.rememberWindowState
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.WindowSceneLayer
import io.github.neoruaa.glasmio.glass.progressiveBlurBackdrop
import io.github.neoruaa.glasmio.window.GlasmioWindow
import io.github.neoruaa.glasmio.window.WindowMaterial
import io.github.neoruaa.glasmio.window.WindowMaterialStatus

@Composable
internal fun ApplicationScope.WindowCompositionDemo() {
    val nativeChoices = when {
        System.getProperty("os.name").startsWith("Windows") -> listOf(WindowMaterial.Mica, WindowMaterial.Acrylic, WindowMaterial.HostAcrylic, WindowMaterial.None)
        System.getProperty("os.name").startsWith("Mac") -> listOf(WindowMaterial.Vibrancy, WindowMaterial.None)
        else -> listOf(WindowMaterial.None)
    }
    var material by remember { mutableStateOf(nativeChoices.first()) }
    var status by remember { mutableStateOf(WindowMaterialStatus.Disabled) }
    var popup by remember { mutableStateOf(false) }
    var appBase by remember { mutableStateOf(false) }
    var dark by remember { mutableStateOf(false) }
    GlasmioTheme(isDark = dark) {
        GlasmioWindow(
            onCloseRequest = ::exitApplication,
            title = "Glasmio Window Composition",
            state = rememberWindowState(width = 780.dp, height = 630.dp),
            material = material,
            dark = dark,
            onCompositionState = { status = it.status },
            sampleableBase = if (appBase) ({
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Brush.linearGradient(listOf(Color(0x8037C19D), Color(0x803F54AF), Color(0x80DC3981))))
                }
            }) else null,
            layers = listOf(
                WindowSceneLayer("scrolling page") {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 112.dp, bottom = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        items(28) { index ->
                            Row(Modifier.fillMaxWidth().height(58.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Canvas(Modifier.weight(1f).fillMaxHeight()) {
                                    val palette = listOf(0xFF2C67BE, 0xFF4DB892, 0xFF7250AE)
                                    for (stripe in 0..9) {
                                        val stripeWidth = size.width / 10f
                                        drawRect(Color(palette[(index + stripe) % palette.size]).copy(alpha = .6f),
                                            Offset(stripe * stripeWidth, 0f), Size(stripeWidth, size.height))
                                    }
                                }
                                Text("Band ${index + 1}", Modifier.width(72.dp).align(Alignment.CenterVertically))
                            }
                        }
                    }
                },
                WindowSceneLayer("floating glass") {
                    GlassSurface(
                        modifier = Modifier.align(Alignment.Center).offset(x = (-46).dp)
                            .size(298.dp, 134.dp).graphicsLayer { rotationZ = -4f },
                        shape = RoundedCornerShape(28.dp), material = NavigationGlassMaterial.RegularMedium,
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("First glass plane") }
                    }
                },
                WindowSceneLayer("progressive chrome") {
                    val backdrop = io.github.neoruaa.glasmio.glass.LocalBlurBackdrop.current
                    Box(
                        Modifier.fillMaxWidth().height(98.dp).progressiveBlurBackdrop(backdrop, 1f, 16.dp)
                            .background(Brush.verticalGradient(listOf(
                                (if (dark) Color.Black else Color.White).copy(alpha = .24f), Color.Transparent,
                            ))),
                    ) {
                        Row(Modifier.align(Alignment.BottomStart).padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (nativeChoices.size > 1) TextButton(onClick = {
                                material = nativeChoices[(nativeChoices.indexOf(material) + 1) % nativeChoices.size]
                            }) { Text(material.name) }
                            TextButton(onClick = { dark = !dark }) { Text(if (dark) "Light" else "Dark") }
                            TextButton(onClick = { popup = !popup }) { Text("Popup") }
                            TextButton(onClick = { appBase = !appBase }) { Text("App base") }
                            Text(if (status == WindowMaterialStatus.AppliedCompositorOnly) "System compositor only"
                                else "Application backdrop")
                        }
                    }
                },
            ),
            foreground = { prior ->
                if (popup) {
                    Box(Modifier.fillMaxSize().clickable { popup = false })
                    GlassSurface(
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 68.dp).size(320.dp, 172.dp),
                        backdrop = prior, shape = RoundedCornerShape(26.dp),
                        material = NavigationGlassMaterial.RegularMedium,
                    ) {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                            Text("Second glass plane")
                            Text("This pane samples the first pane and scrolling page.")
                            TextButton(onClick = { popup = false }) { Text("Close popup") }
                        }
                    }
                }
            },
        )
    }
}
