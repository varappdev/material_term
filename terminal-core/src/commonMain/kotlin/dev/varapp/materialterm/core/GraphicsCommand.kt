package dev.varapp.materialterm.core

/** The keys of a command of the graphics protocol, and where the data after them starts. */
internal class GraphicsCommand private constructor(
    private val values: LongArray,
    var givenMask: Long,
    var dataStart: Int,
) {
    constructor() : this(LongArray(52), 0L, 0)

    /** 0 if it is missing. Can be as large as an unsigned number of 32 bits. */
    fun long(key: Char): Long {
        val idx = keyIndex(key)
        return if ((givenMask and (1L shl idx)) != 0L) values[idx] else 0L
    }

    fun int(key: Char): Int = long(key).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun char(key: Char, default: Char): Char {
        val idx = keyIndex(key)
        return if ((givenMask and (1L shl idx)) != 0L) values[idx].toInt().toChar() else default
    }

    fun has(key: Char): Boolean = (givenMask and (1L shl keyIndex(key))) != 0L

    fun hasAny(mask: Long): Boolean = (givenMask and mask) != 0L

    /** Snapshot for storing the initial command of a multi-chunk upload while reusing the parser's instance. */
    fun copy(): GraphicsCommand = GraphicsCommand(values.copyOf(), givenMask, dataStart)

    /** All keys with a value that isn't the default. */
    val keys: List<Char>
        get() {
            val result = ArrayList<Char>()
            var bits = givenMask
            while (bits != 0L) {
                val idx = bits.countTrailingZeroBits()
                bits = bits and (bits - 1L)
                if (values[idx] != 0L) result += indexToChar(idx)
            }
            return result
        }

    /** The key and its value as the program wrote them. */
    fun text(key: Char): String {
        val value = long(key)
        return "$key=" + if ((LETTER_MASK and (1L shl keyIndex(key))) != 0L) value.toInt().toChar() else value
    }

    /** Parses `key=value,key=value;data` into this instance. Returns false if malformed. */
    fun parseInto(bytes: ByteArray, start: Int, end: Int): Boolean {
        // Fast path for continuation chunks: `m=1;` or `m=0;`.
        if (start + 4 <= end && bytes[start] == 'm'.code.toByte() && bytes[start + 1] == '='.code.toByte() &&
            bytes[start + 3] == ';'.code.toByte()
        ) {
            val digit = bytes[start + 2].toInt() - '0'.code
            if (digit == 0 || digit == 1) {
                val idx = 'm'.code - 'a'.code
                values[idx] = digit.toLong()
                givenMask = 1L shl idx
                dataStart = start + 4
                return true
            }
        }
        var mask = 0L
        var index = start
        while (index < end && bytes[index] != ';'.code.toByte()) {
            if (bytes[index] == ','.code.toByte()) {
                index++
                continue
            }
            val keyByte = bytes[index].toInt()
            val idx = when {
                keyByte in 'a'.code..'z'.code -> keyByte - 'a'.code
                keyByte in 'A'.code..'Z'.code -> keyByte - 'A'.code + 26
                else -> return false
            }
            if (index + 2 >= end || bytes[index + 1] != '='.code.toByte()) return false
            index += 2
            val valueStart = index
            while (index < end && bytes[index] != ','.code.toByte() && bytes[index] != ';'.code.toByte()) index++
            val bit = 1L shl idx
            val value = if ((LETTER_MASK and bit) != 0L) {
                if (index - valueStart != 1 || bytes[valueStart] <= 0) return false
                bytes[valueStart].toLong()
            } else {
                val number = parseLong(bytes, valueStart, index) ?: return false
                if ((SIGNED_MASK and bit) != 0L) {
                    if (number < Int.MIN_VALUE.toLong() || number > Int.MAX_VALUE.toLong()) return false
                } else {
                    if (number < 0L || number > 0xFFFFFFFFL) return false
                }
                number
            }
            values[idx] = value
            mask = mask or bit
        }
        givenMask = mask
        dataStart = minOf(index + 1, end)
        return true
    }

    companion object {
        private const val LETTER_MASK = (1L shl ('a'.code - 'a'.code)) or
            (1L shl ('d'.code - 'a'.code)) or
            (1L shl ('e'.code - 'a'.code)) or
            (1L shl ('o'.code - 'a'.code)) or
            (1L shl ('t'.code - 'a'.code))

        private const val SIGNED_MASK = (1L shl ('z'.code - 'a'.code)) or
            (1L shl ('H'.code - 'A'.code + 26)) or
            (1L shl ('V'.code - 'A'.code + 26))

        /** Bitmask for keys that only appear on the first chunk of an image (`fstvo`). */
        const val CONTENT_MASK = (1L shl ('f'.code - 'a'.code)) or
            (1L shl ('s'.code - 'a'.code)) or
            (1L shl ('t'.code - 'a'.code)) or
            (1L shl ('v'.code - 'a'.code)) or
            (1L shl ('o'.code - 'a'.code))

        private fun keyIndex(key: Char): Int = if (key >= 'a') key.code - 'a'.code else key.code - 'A'.code + 26

        private fun indexToChar(idx: Int): Char = if (idx < 26) ('a'.code + idx).toChar() else ('A'.code + idx - 26).toChar()

        private fun parseLong(bytes: ByteArray, start: Int, end: Int): Long? {
            if (start >= end) return null
            var index = start
            var negative = false
            val first = bytes[index].toInt()
            if (first == '-'.code) {
                negative = true
                index++
            } else if (first == '+'.code) {
                index++
            }
            if (index >= end) return null
            var result = 0L
            while (index < end) {
                val digit = bytes[index++].toInt() - '0'.code
                if (digit !in 0..9) return null
                // Fits signed 32-bit or unsigned 32-bit with room to spare.
                if (result > 0xFFFFFFFFL) return null
                result = result * 10 + digit
            }
            return if (negative) -result else result
        }
    }
}
