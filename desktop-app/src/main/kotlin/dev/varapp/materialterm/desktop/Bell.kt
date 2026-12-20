package dev.varapp.materialterm.desktop

import java.awt.Toolkit
import java.io.File
import java.io.IOException

/** Plays the bell of the desktop. May take a moment. */
internal fun ringBell() {
    if (System.getProperty("os.name") != "Linux") return Toolkit.getDefaultToolkit().beep()
    // AWT would go through X11, and libcanberra's player through GTK.
    if (!File(BELL).exists()) return
    for (player in listOf("pw-play", "paplay")) {
        try {
            ProcessBuilder(player, BELL)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor()
            return
        } catch (_: IOException) {
            // Not installed, so try the next one.
        }
    }
}

/** From the package sound-theme-freedesktop, which most desktops come with. */
private const val BELL = "/usr/share/sounds/freedesktop/stereo/bell.oga"
