package com.winlator.cmod.ui

/** Pemetaan Display Server: label UI <-> nilai extra "displayServer" (java = X11 bawaan, wayland = Wayland). */
object DisplayServerMode {
    const val X11 = "X11"
    const val XPP = "X++"
    const val WAYLAND = "Wayland"
    @JvmField val LABELS = arrayOf(X11, XPP, WAYLAND)

    @JvmStatic fun label(extra: String?): String = if (extra == "wayland") WAYLAND else if (extra == "native") XPP else X11

    @JvmStatic fun extra(label: String?): String = if (label == WAYLAND) "wayland" else if (label == XPP) "native" else "java"
}
