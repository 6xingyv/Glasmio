package io.github.neoruaa.glasmio.ui

import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager

/** AWT returns zero when the driver cannot report the refresh rate (e.g. a virtual display). */
fun desktopRefreshRate(): Float {
    if (GraphicsEnvironment.isHeadless()) return 60f
    val window = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    return window?.graphicsConfiguration?.device?.displayMode?.refreshRate?.takeIf { it > 1 }?.toFloat() ?: 60f
}
