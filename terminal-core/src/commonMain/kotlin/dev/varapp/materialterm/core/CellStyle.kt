package dev.varapp.materialterm.core

import kotlin.jvm.JvmInline

/** A colour as programs give it: the default one, one of 256 in the palette, or RGB. */
@JvmInline
value class TerminalColor internal constructor(internal val bits: Int) {
    val isDefault: Boolean get() = bits == 0
    val isIndexed: Boolean get() = bits ushr 24 == INDEXED

    /** The index in the palette, or 0xRRGGBB. */
    val value: Int get() = bits and 0xFFFFFF

    companion object {
        private const val INDEXED = 1
        private const val RGB = 2

        val Default = TerminalColor(0)
        fun indexed(index: Int) = TerminalColor((INDEXED shl 24) or (index and 0xFF))
        fun rgb(rgb: Int) = TerminalColor((RGB shl 24) or (rgb and 0xFFFFFF))
    }
}

enum class UnderlineStyle { None, Single, Double, Curly, Dotted, Dashed }

/** The colours and attributes of a cell, packed into 26 bits for each colour and 12 for the rest. */
@JvmInline
value class CellStyle internal constructor(internal val bits: Long) {
    val foreground: TerminalColor get() = TerminalColor((bits and COLOR_MASK).toInt())
    val background: TerminalColor get() = TerminalColor(((bits ushr BACKGROUND_SHIFT) and COLOR_MASK).toInt())
    val bold: Boolean get() = has(BOLD)
    val dim: Boolean get() = has(DIM)
    val italic: Boolean get() = has(ITALIC)
    val inverse: Boolean get() = has(INVERSE)
    val hidden: Boolean get() = has(HIDDEN)
    val strikethrough: Boolean get() = has(STRIKETHROUGH)
    val underline: UnderlineStyle get() = UnderlineStyle.entries[((bits ushr UNDERLINE_SHIFT) and 7).toInt()]

    private fun has(flag: Long) = bits and flag != 0L

    internal fun with(flag: Long) = CellStyle(bits or flag)
    internal fun without(flag: Long) = CellStyle(bits and flag.inv())
    internal fun withForeground(color: TerminalColor) =
        CellStyle((bits and COLOR_MASK.inv()) or color.bits.toLong())

    internal fun withBackground(color: TerminalColor) =
        CellStyle((bits and (COLOR_MASK shl BACKGROUND_SHIFT).inv()) or (color.bits.toLong() shl BACKGROUND_SHIFT))

    internal fun withUnderline(style: UnderlineStyle) =
        CellStyle((bits and (7L shl UNDERLINE_SHIFT).inv()) or (style.ordinal.toLong() shl UNDERLINE_SHIFT))

    /** What an erased cell keeps of the current style. */
    internal val erased: CellStyle get() = CellStyle(bits and (COLOR_MASK shl BACKGROUND_SHIFT))

    companion object {
        val Default = CellStyle(0)

        private const val COLOR_MASK = 0x3FFFFFFL
        private const val BACKGROUND_SHIFT = 26
        private const val UNDERLINE_SHIFT = 60
        internal const val BOLD = 1L shl 52
        internal const val DIM = 1L shl 53
        internal const val ITALIC = 1L shl 54
        internal const val INVERSE = 1L shl 55
        internal const val HIDDEN = 1L shl 56
        internal const val STRIKETHROUGH = 1L shl 57
    }
}
