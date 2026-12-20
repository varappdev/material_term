package dev.varapp.materialterm.core

/** The numbers of a control sequence. Those after a colon belong to the one before them. */
internal class CsiParameters {
    internal val values = IntArray(MAX)
    internal val isSub = BooleanArray(MAX)
    var count = 0
        internal set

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

    internal companion object {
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

    /** Bytes in `[start, end)`. They are only valid during the call. */
    fun apc(bytes: ByteArray, start: Int, end: Int)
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
            if (remainingBytes != 0) {
                decode(bytes[index++].toInt() and 0xFF)
                continue
            }
            index = when (state) {
                State.Ground -> feedGround(bytes, index, length)
                State.Csi -> if (intermediate == null) feedCsi(bytes, index, length) else {
                    decode(bytes[index].toInt() and 0xFF)
                    index + 1
                }
                State.Apc -> feedApc(bytes, index, length)
                else -> {
                    decode(bytes[index].toInt() and 0xFF)
                    index + 1
                }
            }
        }
    }

    /** Runs plain text, C0 controls and 2- or 3-byte UTF-8 directly until a sequence starts. */
    private fun feedGround(bytes: ByteArray, start: Int, length: Int): Int {
        var index = start
        while (index < length) {
            val b = bytes[index].toInt()
            if (b >= 0x20) {
                if (b != 0x7F) handler.print(b)
                index++
            } else if (b == 0x1B) {
                if (index + 1 < length) {
                    val next = bytes[index + 1].toInt()
                    if (next == '['.code) {
                        enter(State.Csi)
                        return index + 2
                    }
                    if (next == '_'.code) {
                        state = State.Apc
                        dataSize = 0
                        return index + 2
                    }
                }
                enter(State.Escape)
                return index + 1
            } else if (b >= 0) {
                if (b != 0x18 && b != 0x1A) handler.control(b)
                index++
            } else {
                val u = b and 0xFF
                if (u in 0xE0..0xEF && index + 2 < length) {
                    val b1 = bytes[index + 1].toInt()
                    val b2 = bytes[index + 2].toInt()
                    if ((b1 and 0xC0) == 0x80 && (b2 and 0xC0) == 0x80) {
                        val cp = ((u and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)
                        index += 3
                        handler.print(if (cp >= 0x800 && cp !in 0xD800..0xDFFF) cp else REPLACEMENT)
                        continue
                    }
                } else if (u in 0xC2..0xDF && index + 1 < length) {
                    val b1 = bytes[index + 1].toInt()
                    if ((b1 and 0xC0) == 0x80) {
                        val cp = ((u and 0x1F) shl 6) or (b1 and 0x3F)
                        index += 2
                        if (cp >= 0xA0) handler.print(cp)
                        continue
                    }
                }
                decode(u)
                return index + 1
            }
        }
        return index
    }

    /** Parses numeric CSI sequences without per-byte UTF-8 or state dispatch. */
    private fun feedCsi(bytes: ByteArray, start: Int, length: Int): Int {
        var index = start
        val params = parameters
        val values = params.values
        val isSub = params.isSub
        var count = params.count
        var current = if (count > 0) values[count - 1] else 0
        while (index < length) {
            val b = bytes[index].toInt()
            if (b in '0'.code..'9'.code) {
                if (count == 0) {
                    isSub[0] = false
                    count = 1
                    current = b - '0'.code
                } else {
                    val next = current * 10 + (b - '0'.code)
                    current = if (next > 99_999) 99_999 else next
                }
                index++
            } else if (b == ';'.code) {
                if (count == 0) {
                    values[0] = 0
                    isSub[0] = false
                    values[1] = 0
                    isSub[1] = false
                    count = 2
                    current = 0
                } else if (count < CsiParameters.MAX) {
                    values[count - 1] = current
                    isSub[count] = false
                    count++
                    current = 0
                }
                index++
            } else if (b in 0x40..0x7E) {
                if (count > 0) values[count - 1] = current
                params.count = count
                state = State.Ground
                handler.csi(prefix, params, null, b.toChar())
                return index + 1
            } else if (b == ':'.code) {
                if (count == 0) {
                    values[0] = 0
                    isSub[0] = false
                    values[1] = 0
                    isSub[1] = true
                    count = 2
                    current = 0
                } else if (count < CsiParameters.MAX) {
                    values[count - 1] = current
                    isSub[count] = true
                    count++
                    current = 0
                }
                index++
            } else if (b in '<'.code..'?'.code && count == 0 && prefix == null) {
                prefix = b.toChar()
                index++
            } else {
                if (count > 0) values[count - 1] = current
                params.count = count
                decode(b and 0xFF)
                return index + 1
            }
        }
        if (count > 0) values[count - 1] = current
        params.count = count
        return index
    }

    /** Takes APC payload directly when complete in [bytes], falling back to [data] across chunks. */
    private fun feedApc(bytes: ByteArray, start: Int, length: Int): Int {
        var end = start
        // Scan 4 bytes at a time: ((b - 0x20) or b) >= 0 holds iff signed byte b is in 0x20..0x7F.
        val fastLimit = length - 3
        while (end < fastLimit) {
            val b0 = bytes[end].toInt()
            val b1 = bytes[end + 1].toInt()
            val b2 = bytes[end + 2].toInt()
            val b3 = bytes[end + 3].toInt()
            if ((((b0 - 0x20) or b0) or ((b1 - 0x20) or b1) or ((b2 - 0x20) or b2) or ((b3 - 0x20) or b3)) < 0) break
            end += 4
        }
        while (end < length && bytes[end] >= 0x20) end++
        if (dataSize == 0 && end < length) {
            val term = bytes[end].toInt()
            if (term == 0x1B || term == BEL) {
                val count = end - start
                if (count <= MAX_STRING) handler.apc(bytes, start, end)
                if (term == 0x1B) {
                    if (end + 1 < length && bytes[end + 1] == '\\'.code.toByte()) {
                        state = State.Ground
                        return end + 2
                    }
                    enter(State.Escape)
                    return end + 1
                }
                state = State.Ground
                return end + 1
            }
        }
        val count = end - start
        if (count > 0) {
            val size = dataSize + count
            if (size > MAX_STRING) {
                state = State.IgnoredString
                dataSize = 0
                return end
            }
            if (size > data.size) data = data.copyOf(maxOf(size, data.size * 2))
            bytes.copyInto(data, dataSize, start, end)
            dataSize = size
        }
        if (end < length) {
            val term = bytes[end].toInt()
            if (term == 0x1B && end + 1 < length && bytes[end + 1] == '\\'.code.toByte()) {
                val len = dataSize
                dataSize = 0
                state = State.Ground
                handler.apc(data, 0, len)
                return end + 2
            }
            decode(term and 0xFF)
            return end + 1
        }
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
        when (state) {
            State.Osc -> {
                val text = string.toString()
                string.clear()
                handler.osc(text)
            }
            State.Dcs -> {
                val text = string.toString()
                string.clear()
                handler.dcs(text)
            }
            State.Apc -> {
                val len = dataSize
                dataSize = 0
                handler.apc(data, 0, len)
            }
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
