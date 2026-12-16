package io.github.neoruaa.glasmio.scaffold

import java.util.Locale
import java.util.ResourceBundle

internal fun desktopScrollPositionLabel(localeTag: String): String =
    ResourceBundle.getBundle(
        "io.github.neoruaa.glasmio.scaffold.Strings",
        Locale.forLanguageTag(localeTag),
        ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES),
    ).getString("glasmio_scroll_position")
