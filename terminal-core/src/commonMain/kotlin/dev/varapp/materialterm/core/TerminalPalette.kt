package dev.varapp.materialterm.core

/** The colours of a terminal, each as 0xRRGGBB. [indexed] holds the 256 that programs pick by number. */
data class TerminalPalette(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val selection: Int,
    val indexed: List<Int>,
) {
    init {
        require(indexed.size == 256) { "Expected 256 indexed colours, got ${indexed.size}" }
    }

    companion object {
        /** Extends the 16 ANSI colours with the usual 6×6×6 cube and 24 shades of grey. */
        fun fromAnsi(foreground: Int, background: Int, cursor: Int, selection: Int, ansi: List<Int>): TerminalPalette {
            require(ansi.size == 16) { "Expected 16 ANSI colours, got ${ansi.size}" }
            fun level(step: Int) = if (step == 0) 0 else 55 + step * 40
            val cube = List(216) { (level(it / 36) shl 16) or (level(it / 6 % 6) shl 8) or level(it % 6) }
            val greys = List(24) { (8 + it * 10) * 0x010101 }
            return TerminalPalette(foreground, background, cursor, selection, ansi + cube + greys)
        }

        val Dark = fromAnsi(
            foreground = 0xE3E2E9, background = 0x121318, cursor = 0xB4C5FF, selection = 0x3F4759,
            ansi = listOf(
                0x2A2B31, 0xFF8A80, 0x8BD88F, 0xE9C46A, 0x8AB4F8, 0xD7A6F5, 0x7FD6D9, 0xC6C6D0,
                0x73757F, 0xFFB4AB, 0xA8F5AB, 0xFFE08A, 0xB4C5FF, 0xEBC4FF, 0xA1F0F3, 0xFAF8FF,
            ),
        )

        val Light = fromAnsi(
            foreground = 0x1A1B21, background = 0xFAF8FF, cursor = 0x485D92, selection = 0xC9D4F5,
            ansi = listOf(
                0x1A1B21, 0xB3261E, 0x1E6B2B, 0x7A5900, 0x2F5DA8, 0x7B3F9D, 0x00696C, 0x757780,
                0x5A5C66, 0xD23B32, 0x2E8540, 0x946D00, 0x3F73CC, 0x9654BA, 0x008185, 0x45464F,
            ),
        )
    }
}
