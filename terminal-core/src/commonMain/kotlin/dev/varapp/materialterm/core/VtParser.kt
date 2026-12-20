package dev.varapp.materialterm.core

/** The numbers of a control sequence. Those after a colon belong to the one before them. */
internal class CsiParameters {
    private val values = IntArray(MAX)
    private val isSub = BooleanArray(MAX)
    var count = 0
        private set

    /** The number at [index], or [default] if it is missing or 0. */
    fun get(index: Int, default: Int = 0): Int =
        if (index < count && values[index] != 0) values[index] else default

    fun isSub(index: Int): Boolean = index < count && isSub[index]

    fun clear() {
        count = 0
    }

    fun digit(digit: Int) {
        if (count == 0) next(false)
        if (count <= MAX) values[count - 1] = (values[count - 1] * 10 + digit).coerceAtMost(99_999)
    }

    fun separator(sub: Boolean) {
        if (count == 0) next(false)
        next(sub)
    }

    private fun next(sub: Boolean) {
        if (count == MAX) return
        values[count] = 0
        isSub[count] = sub
        count++
    }

    private companion object {
        const val MAX = 32
    }
}

internal interface VtHandler {
    fun print(codePoint: Int)
    fun control(code: Int)
    fun escape(intermediate: Char?, final: Char)

    /** [prefix] is one of `<=>?`, and [intermediate] the character right before [final]. */
    fun csi(prefix: Char?, parameters: CsiParameters, intermediate: Char?, final: Char)
    fun osc(text: String)
    fun dcs(text: String)

    /** The first [length] of [bytes]. They are only valid during the call. */
    fun apc(bytes: ByteArray, length: Int)
}

/**
 * Splits the output of a program into text and control sequences. Follows the state machine of
 * https://vt100.net/emu/dec_ansi_parser, except that it works on code points instead of bytes.
 */
internal class VtParser(private val handler: VtHandler) {
    /** Those from [Osc] on contain a string. */
    private enum class State { Ground, Escape, Csi, CsiIgnore, Osc, Dcs, Apc, IgnoredString }

    private var state = State.Ground
    private var prefix: Char? = null
    private var intermediate: Char? = null
    private val parameters = CsiParameters()

    /** What the current OSC or DCS contains. */
    private val string = StringBuilder()

    /** What the current APC contains. Those are for images, so they are large and not text. */
    private var data = ByteArray(8 * 1024)
    private var dataSize = 0

    private var codePoint = 0
    private var remainingBytes = 0
    private var smallest = 0

    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        var index = 0
        while (index < length) {
            while (state == State.Apc && index < length) {
                index = addData(bytes, index, length)
                if (index < length) decode(bytes[index++].toInt() and 0xFF)
            }
            index = decode(bytes, index, length)
        }
    }

    /** Stops where an APC begins. Returns where that is. */
    private fun decode(bytes: ByteArray, start: Int, length: Int): Int {
        for (index in start until length) {
            val byte = bytes[index].toInt() and 0xFF
            decode(byte)
            // An APC starts with this. Looking at the state after every byte costs a tenth of the speed.
            if (byte == '_'.code && state == State.Apc) return index + 1
        }
        return length
    }

    /** Takes everything until the next control character at once. Returns where that is. */
    private fun addData(bytes: ByteArray, start: Int, length: Int): Int {
        var end = start
        while (end < length && bytes[end] >= 0x20) end++
        val size = dataSize + end - start
        if (size > MAX_STRING) {
            state = State.IgnoredString
            return end
        }
        if (size > data.size) data = data.copyOf(maxOf(size, data.size * 2))
        bytes.copyInto(data, dataSize, start, end)
        dataSize = size
        return end
    }

    private fun decode(byte: Int) {
        if (remainingBytes > 0) {
            if (byte and 0xC0 == 0x80) {
                codePoint = (codePoint shl 6) or (byte and 0x3F)
                if (--remainingBytes == 0) {
                    val isValid = codePoint in smallest..0x10FFFF && codePoint !in 0xD800..0xDFFF
                    accept(if (isValid) codePoint else REPLACEMENT)
                }
                return
            }
            remainingBytes = 0
            accept(REPLACEMENT)
        }
        when {
            byte < 0x80 -> accept(byte)
            byte in 0xC2..0xDF -> startCodePoint(byte and 0x1F, 1, 0x80)
            byte in 0xE0..0xEF -> startCodePoint(byte and 0x0F, 2, 0x800)
            byte in 0xF0..0xF4 -> startCodePoint(byte and 0x07, 3, 0x10000)
            else -> accept(REPLACEMENT)
        }
    }

    private fun startCodePoint(bits: Int, remaining: Int, smallest: Int) {
        codePoint = bits
        remainingBytes = remaining
        this.smallest = smallest
    }

    private fun accept(code: Int) {
        // These work in the middle of any sequence.
        when (code) {
            0x1B -> {
                // It may be the start of the ESC \ that ends the string.
                if (state >= State.Osc) finishString()
                enter(State.Escape)
                return
            }
            0x18, 0x1A -> {
                state = State.Ground
                return
            }
        }
        when (state) {
            State.Ground -> when {
                code < 0x20 -> handler.control(code)
                code in 0x7F..0x9F -> {}
                else -> handler.print(code)
            }
            State.Escape -> escape(code)
            State.Csi, State.CsiIgnore -> csi(code)
            State.Osc -> when {
                code == BEL -> {
                    finishString()
                    state = State.Ground
                }
                code >= 0x20 -> addToString(code)
            }
            State.Dcs -> addToString(code)
            // The contents of an APC don't get here.
            State.Apc, State.IgnoredString -> if (code == BEL) {
                finishString()
                state = State.Ground
            }
        }
    }

    private fun enter(state: State) {
        this.state = state
        prefix = null
        intermediate = null
        parameters.clear()
    }

    private fun escape(code: Int) {
        when {
            code < 0x20 -> handler.control(code)
            code < 0x30 -> intermediate = code.toChar()
            code >= 0x7F -> {}
            intermediate == null && code == '['.code -> enter(State.Csi)
            intermediate == null && code == ']'.code -> {
                string.clear()
                state = State.Osc
            }
            intermediate == null && code == 'P'.code -> {
                string.clear()
                state = State.Dcs
            }
            intermediate == null && code == '_'.code -> {
                dataSize = 0
                state = State.Apc
            }
            intermediate == null && code.toChar() in "X^" -> state = State.IgnoredString
            else -> {
                state = State.Ground
                handler.escape(intermediate, code.toChar())
            }
        }
    }

    private fun csi(code: Int) {
        when {
            code < 0x20 -> handler.control(code)
            code < 0x30 -> intermediate = code.toChar()
            code >= 0x7F -> {}
            code >= 0x40 -> {
                val isIgnored = state == State.CsiIgnore
                state = State.Ground
                if (!isIgnored) handler.csi(prefix, parameters, intermediate, code.toChar())
            }
            intermediate != null -> state = State.CsiIgnore
            code <= '9'.code -> parameters.digit(code - '0'.code)
            code == ':'.code -> parameters.separator(sub = true)
            code == ';'.code -> parameters.separator(sub = false)
            parameters.count == 0 && prefix == null -> prefix = code.toChar()
            else -> state = State.CsiIgnore
        }
    }

    private fun addToString(code: Int) {
        // Half of it would be worse than nothing.
        if (string.length < MAX_STRING) string.appendCodePoint(code) else state = State.IgnoredString
    }

    private fun finishString() {
        val text = string.toString()
        string.clear()
        when (state) {
            State.Osc -> handler.osc(text)
            State.Dcs -> handler.dcs(text)
            State.Apc -> handler.apc(data, dataSize)
            else -> {}
        }
    }

    private companion object {
        const val BEL = 0x07
        const val REPLACEMENT = 0xFFFD

        /** Has to be enough for what programs copy to the clipboard, and for images that they send in one piece. */
        const val MAX_STRING = 8 * 1024 * 1024
    }
}
