package dev.varapp.materialterm.core

/** The keys of a command of the graphics protocol, and where the data after them starts. */
internal class GraphicsCommand private constructor(private val values: LongArray, private val given: BooleanArray, val dataStart: Int) {
    /** 0 if it is missing. Can be as large as an unsigned number of 32 bits. */
    fun long(key: Char): Long = values[key.code]
    fun int(key: Char): Int = values[key.code].coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    fun char(key: Char, default: Char): Char = if (has(key)) values[key.code].toInt().toChar() else default
    fun has(key: Char): Boolean = given[key.code]

    /** All keys with a value that isn't the default. */
    val keys: List<Char> get() = given.indices.filter { given[it] && values[it] != 0L }.map { it.toChar() }

    /** The key and its value as the program wrote them. */
    fun text(key: Char) = "$key=" + if (key in LETTERS) values[key.code].toInt().toChar() else values[key.code]

    companion object {
        /** The keys whose value is a letter. */
        private const val LETTERS = "adeot"
        private const val SIGNED = "zHV"

        /** Reads `key=value,key=value;data`. Null if it is malformed. */
        fun parse(bytes: ByteArray, start: Int, end: Int): GraphicsCommand? {
            val values = LongArray(128)
            val given = BooleanArray(128)
            var index = start
            while (index < end && bytes[index] != ';'.code.toByte()) {
                if (bytes[index] == ','.code.toByte()) {
                    index++
                    continue
                }
                val key = bytes[index].toInt().toChar()
                if (key !in 'a'..'z' && key !in 'A'..'Z' || index + 2 >= end || bytes[index + 1] != '='.code.toByte()) return null
                index += 2
                val valueStart = index
                while (index < end && bytes[index] != ','.code.toByte() && bytes[index] != ';'.code.toByte()) index++
                val value = if (key in LETTERS) {
                    if (index - valueStart != 1 || bytes[valueStart] <= 0) return null
                    bytes[valueStart].toLong()
                } else {
                    val number = parseLong(bytes, valueStart, index) ?: return null
                    val range = if (key in SIGNED) Int.MIN_VALUE.toLong()..Int.MAX_VALUE else 0L..0xFFFFFFFF
                    if (number !in range) return null
                    number
                }
                values[key.code] = value
                given[key.code] = true
            }
            return GraphicsCommand(values, given, minOf(index + 1, end))
        }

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
