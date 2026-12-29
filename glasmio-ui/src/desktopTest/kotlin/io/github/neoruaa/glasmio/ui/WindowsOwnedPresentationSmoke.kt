/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess
import kotlinx.coroutines.delay

/** No-account, no-input Windows verification of the real Glasmio call sites. */
fun main(args: Array<String>) {
    val kind = args.firstOrNull() ?: "menu"
    require(kind in setOf("menu", "popover", "alert", "sheet"))
    System.setProperty("compose.layers.type", "WINDOW")
    System.setProperty("glasmio.windows.ownedPresentation.trace", "true")
    val drew = AtomicBoolean(false)
    Thread({
        Thread.sleep(30_000)
        println("GLASMIO OWNED SMOKE timeout kind=$kind")
        exitProcess(5)
    }, "owned-smoke-timeout").apply { isDaemon = true; start() }
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "Glasmio isolated owned presentation",
            state = rememberWindowState(
                position = WindowPosition.Aligned(Alignment.Center), width = 720.dp, height = 480.dp,
            ),
        ) {
            val owner = window
            var open by remember { mutableStateOf(false) }
            LaunchedEffect(owner) {
                delay(1700)
                println("GLASMIO OWNED SMOKE opening kind=$kind renderer=${owner.renderApi} dpi=${owner.graphicsConfiguration.defaultTransform.scaleX}")
                open = true
                delay(2000)
                val peers = owner.ownedWindows.filter { it.isShowing }
                val passes = peers.size == 1 && peers.single().owner === owner && drew.get()
                println("GLASMIO OWNED SMOKE running kind=$kind children=${peers.size} drew=${drew.get()} transparent=${peers.singleOrNull()?.isOpaque == false} foreground=${peers.any { it.isActive } || owner.isActive}")
                open = false
                delay(1100)
                val closed = peers.none { it.isDisplayable || it.isShowing }
                println("GLASMIO OWNED SMOKE dismissed closed=$closed")
                open = true
                delay(900)
                val reopening = owner.ownedWindows.filter { it.isShowing }
                owner.dispose()
                val survivors = reopening.count { it.isDisplayable || it.isShowing }
                println("GLASMIO OWNED SMOKE owner-close before=${reopening.size} survivors=$survivors")
                if (!passes || !closed || reopening.size != 1 || survivors != 0) exitProcess(4)
                exitApplication()
            }
            GlasmioTheme(isDark = false) {
                GlasmioBackdropHost(sampledColor = Color(0xFF64B3A1), modifier = Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().background(Color(0xFF64B3A1)), contentAlignment = Alignment.Center) {
                        TogglePresentation(kind, open, { open = it }, drew)
                    }
                }
            }
        }
    }
}

@Composable
private fun TogglePresentation(kind: String, open: Boolean, setOpen: (Boolean) -> Unit, drew: AtomicBoolean) {
    when (kind) {
        "menu" -> GlasmioMenu(
            expanded = open, onExpandedChange = setOpen, itemCount = 1,
            anchor = { onClick -> TextButton(onClick = onClick) { Text("Menu") } },
        ) { _, _ -> SmokeMarker(drew) }
        "popover" -> GlasmioPopover(
            visible = open, onDismissRequest = { setOpen(false) }, adaptToSheet = false,
            anchor = { TextButton(onClick = { setOpen(true) }) { Text("Popover") } },
        ) { SmokeMarker(drew) }
        "alert" -> GlasmioAlertDialog(
            visible = open, onDismissRequest = { setOpen(false) }, title = "Alert",
        ) { SmokeMarker(drew) }
        "sheet" -> GlasmioBottomSheet(
            visible = open, onDismissRequest = { setOpen(false) }, title = "Sheet", fitContent = true,
        ) { SmokeMarker(drew) }
    }
}

@Composable
private fun SmokeMarker(drew: AtomicBoolean) {
    Box(Modifier.size(144.dp, 52.dp).background(Color(0xFFF2B143)).drawWithContent {
        drawContent()
        if (size.width > 0 && size.height > 0 && drew.compareAndSet(false, true)) {
            println("GLASMIO OWNED SMOKE marker physical=${size.width}x${size.height}")
        }
    })
}
