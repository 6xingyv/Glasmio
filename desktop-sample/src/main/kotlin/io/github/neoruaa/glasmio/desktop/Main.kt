package io.github.neoruaa.glasmio.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.preference.GlasmioEditTextPreference
import io.github.neoruaa.glasmio.preference.GlasmioListPreference
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.scaffold.GlasmioScaffold
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt

fun main(args: Array<String>) = application {
    if ("--window-composition" in args) {
        WindowCompositionDemo()
        return@application
    }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Glasmio",
        state = rememberWindowState(width = 844.dp, height = 692.dp),
    ) {
        Studio()
    }
}

private enum class Palette(val colors: List<Color>) {
    Tide(listOf(Color(0xFF12275E), Color(0xFF467AE0), Color(0xFF92DFDC))),
    Bloom(listOf(Color(0xFF571F59), Color(0xFFFF7075), Color(0xFFFFCA81))),
    Moss(listOf(Color(0xFF153B36), Color(0xFF348780), Color(0xFFD2D87A))),
}

@Composable
fun Studio() {
    var title by remember { mutableStateOf("Glasmio") }
    var palette by remember { mutableStateOf(Palette.Tide) }
    var dark by remember { mutableStateOf(false) }
    var reduced by remember { mutableStateOf(false) }
    var diffusion by remember { mutableFloatStateOf(.5f) }
    GlasmioTheme(
        isDark = dark,
        appearance = GlassAppearance(reduceTransparency = reduced, glassDiffusion = diffusion),
    ) {
        // Preference dialogs need a stable parent, outside the scrolled live glass preview.
        GlasmioBackdropHost(sampledColor = LocalGlassColors.current.groupedBackground, modifier = Modifier.fillMaxSize()) {
            val page = rememberLayerBackdrop()
            GlasmioScaffold(Modifier.layerBackdrop(page, reuseContent = true).trackBackdropPosition(page)) { padding ->
                Column(
                    Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    val width = Modifier.widthIn(max = 590.dp).fillMaxWidth()
                    GlasmioBackdropHost(
                        modifier = width.height(256.dp).clip(RoundedCornerShape(28.dp)),
                        sampledContent = {
                            Canvas(Modifier.fillMaxSize()) {
                                val (ink, blue, sky) = palette.colors
                                drawRect(Brush.linearGradient(listOf(ink, blue, sky)))
                                drawCircle(Brush.linearGradient(listOf(sky, ink)), size.height * .74f,
                                    Offset(size.width * .22f, size.height * 1.11f))
                                drawCircle(Brush.linearGradient(listOf(blue, sky)), size.height * .7f,
                                    Offset(size.width * .76f, size.height * .07f))
                                drawCircle(Brush.linearGradient(listOf(sky, blue)), size.height * .28f,
                                    Offset(size.width * .79f, size.height * .82f))
                                drawRect(Brush.verticalGradient(listOf(ink.copy(alpha = .65f), Color.Transparent),
                                    endY = size.height * .56f))
                            }
                        },
                        overlayContent = { backdrop ->
                            Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Text(title, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                GlassSurface(Modifier.fillMaxWidth(), backdrop = backdrop) {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("Diffusion", fontWeight = FontWeight.Medium)
                                            Text("${(diffusion * 100).roundToInt()}%")
                                        }
                                        GlasmioSlider(
                                            value = diffusion,
                                            onValueChange = { diffusion = it },
                                            backdrop = backdrop,
                                            enabled = !reduced,
                                            modifier = Modifier.semantics { contentDescription = "Diffusion" },
                                        )
                                    }
                                }
                            }
                        },
                    )
                    // Only modal dialogs sample the page. Never feed this capture back into its own source.
                    CompositionLocalProvider(LocalBlurBackdrop provides page) {
                        GlasmioGroupedList(width) {
                            GlasmioListPreference(
                                title = { Text("Palette") },
                                values = Palette.entries,
                                selectedValue = palette,
                                valueText = { it.name },
                                onValueSelected = { palette = it },
                                showTopSeparator = false,
                            )
                            GlasmioEditTextPreference(
                                title = { Text("Title") }, value = title, onValueChange = { title = it.trim() },
                                isInputValid = { it.isNotBlank() && it.length <= 40 },
                            )
                            GlasmioSwitchPreference(
                                title = { Text("Dark mode") }, checked = dark,
                                onCheckedChange = { dark = it }, rowClickable = true,
                                switchContentDescription = "Dark mode",
                            )
                            GlasmioSwitchPreference(
                                title = { Text("Reduce transparency") }, checked = reduced,
                                onCheckedChange = { reduced = it }, rowClickable = true,
                                switchContentDescription = "Reduce transparency",
                            )
                        }
                    }
                    GlasmioBackdropHost(
                        sampledColor = LocalGlassColors.current.groupedBackground,
                        modifier = width.height(60.dp),
                    ) { backdrop ->
                        GlasmioButton(
                            modifier = Modifier.align(Alignment.Center),
                            backdrop = backdrop,
                            size = GlasmioButtonSize.Medium,
                            onClick = {
                                title = "Glasmio"
                                palette = Palette.Tide
                                dark = false
                                reduced = false
                                diffusion = .5f
                            },
                        ) { Text("Reset") }
                    }
                }
            }
        }
    }
}
