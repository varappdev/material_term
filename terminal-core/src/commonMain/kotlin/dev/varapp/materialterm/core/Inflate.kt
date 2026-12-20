package dev.varapp.materialterm.core

/** Data that isn't what it claims to be. */
internal class CorruptDataException(message: String) : Exception(message)

private fun check(isValid: Boolean, message: String) {
    if (!isValid) throw CorruptDataException(message)
}

/**
 * Unpacks data in the zlib format (RFC 1950). Stops at [limit] bytes, so that a few of them can't fill the memory.
 * Common Kotlin has nothing for this.
 */
internal fun inflate(data: ByteArray, limit: Int, expected: Int = data.size, length: Int = data.size): ByteArray {
    check(length >= 2 && data[0].toInt() and 0x0F == 8 && data[1].toInt() and 0x20 == 0, "Not in the zlib format")
    return Inflater(data, 2, length, limit, expected.coerceIn(minOf(limit, 1024), limit)).run()
}

/** The codes of one alphabet. Short ones are looked up at once, and the others bit by bit. */
private class HuffmanCodes(lengths: IntArray, from: Int, count: Int) {
    private val counts = IntArray(MAX_LENGTH + 1)
    private val symbols = IntArray(count)

    /** By the next bits of the input: the symbol, and the length of its code in the lowest 4 bits. */
    private val short = IntArray(1 shl SHORT_LENGTH)

    init {
        for (index in 0 until count) counts[lengths[from + index]]++
        counts[0] = 0
        val next = IntArray(MAX_LENGTH + 2)
        var free = 1
        for (length in 1..MAX_LENGTH) {
            free = free * 2 - counts[length]
            check(free >= 0, "Too many codes")
            next[length + 1] = next[length] + counts[length]
        }
        for (symbol in 0 until count) {
            val length = lengths[from + symbol]
            if (length != 0) symbols[next[length]++] = symbol
        }

        var code = 0
        var index = 0
        for (length in 1..SHORT_LENGTH) {
            repeat(counts[length]) {
                var bits = 0
                for (bit in 0 until length) if (code and (1 shl bit) != 0) bits = bits or (1 shl (length - 1 - bit))
                while (bits < short.size) {
                    short[bits] = (symbols[index] shl 4) or length
                    bits += 1 shl length
                }
                code++
                index++
            }
            code = code shl 1
        }
    }

    /** The symbol that [bits] start with, and the length of its code in the lowest 4 bits. */
    fun decode(bits: Int): Int {
        val entry = short[bits and (short.size - 1)]
        if (entry != 0) return entry
        var code = 0
        var first = 0
        var index = 0
        for (length in 1..MAX_LENGTH) {
            code = code or ((bits ushr (length - 1)) and 1)
            val count = counts[length]
            if (code - first < count) return (symbols[index + code - first] shl 4) or length
            index += count
            first = (first + count) shl 1
            code = code shl 1
        }
        throw CorruptDataException("Unknown code")
    }

    private companion object {
        const val MAX_LENGTH = 15
        const val SHORT_LENGTH = 10
    }
}

private class Inflater(
    private val input: ByteArray,
    private var position: Int,
    private val inputLength: Int,
    private val limit: Int,
    capacity: Int,
) {
    private var output = ByteArray(capacity)
    private var size = 0
    private var bits = 0L
    private var bitCount = 0

    fun run(): ByteArray {
        do {
            val isLast = take(1) == 1
            when (take(2)) {
                0 -> copyStored()
                1 -> decode(FIXED_LITERALS, FIXED_DISTANCES)
                2 -> decodeDynamic()
                else -> throw CorruptDataException("Unknown block")
            }
        } while (!isLast && size < limit)
        return if (size == output.size) output else output.copyOf(size)
    }

    private fun fill() {
        while (bitCount <= 48) {
            // Looking ahead may go past the end, but using what isn't there may not.
            check(position < inputLength + 8, "The data ends too early")
            val byte = if (position < inputLength) input[position].toLong() and 0xFF else 0
            position++
            bits = bits or (byte shl bitCount)
            bitCount += 8
        }
    }

    private fun take(count: Int): Int {
        if (bitCount < count) fill()
        val value = (bits and ((1L shl count) - 1)).toInt()
        bits = bits ushr count
        bitCount -= count
        return value
    }

    private fun take(codes: HuffmanCodes): Int {
        if (bitCount < 15) fill()
        val entry = codes.decode(bits.toInt())
        val length = entry and 15
        bits = bits ushr length
        bitCount -= length
        return entry ushr 4
    }

    private fun reserve(count: Int) {
        if (size + count <= output.size) return
        output = output.copyOf(maxOf(size + count, (output.size * 2L).coerceAtMost(limit.toLong()).toInt()))
    }

    private fun copyStored() {
        take(bitCount and 7)
        val length = take(16)
        check(take(16) == length.inv() and 0xFFFF, "Wrong length")
        val start = position - bitCount / 8
        bits = 0
        bitCount = 0
        check(start + length <= inputLength, "The data ends too early")
        val count = minOf(length, limit - size)
        reserve(count)
        input.copyInto(output, size, start, start + count)
        size += count
        position = start + length
    }

    private fun decodeDynamic() {
        val literals = take(5) + 257
        val distances = take(5) + 1
        val lengths = IntArray(LENGTH_ORDER.size)
        repeat(take(4) + 4) { lengths[LENGTH_ORDER[it]] = take(3) }
        val lengthCodes = HuffmanCodes(lengths, 0, lengths.size)
        val all = IntArray(literals + distances)
        var index = 0
        while (index < all.size) {
            val symbol = take(lengthCodes)
            if (symbol < 16) {
                all[index++] = symbol
                continue
            }
            check(symbol != 16 || index > 0, "Nothing to repeat")
            val value = if (symbol == 16) all[index - 1] else 0
            val count = when (symbol) {
                16 -> 3 + take(2)
                17 -> 3 + take(3)
                else -> 11 + take(7)
            }
            check(index + count <= all.size, "Too many lengths")
            all.fill(value, index, index + count)
            index += count
        }
        decode(HuffmanCodes(all, 0, literals), HuffmanCodes(all, literals, distances))
    }

    private fun decode(literals: HuffmanCodes, distances: HuffmanCodes) {
        while (size < limit) {
            val symbol = take(literals)
            if (symbol < 256) {
                reserve(1)
                output[size++] = symbol.toByte()
                continue
            }
            if (symbol == 256) return
            check(symbol <= 285, "Unknown length")
            val length = LENGTHS[symbol - 257] + take(LENGTH_BITS[symbol - 257])
            val distanceSymbol = take(distances)
            check(distanceSymbol < 30, "Unknown distance")
            val distance = DISTANCES[distanceSymbol] + take(DISTANCE_BITS[distanceSymbol])
            check(distance <= size, "Too far back")
            val count = minOf(length, limit - size)
            reserve(count)
            if (distance >= count) {
                output.copyInto(output, size, size - distance, size - distance + count)
            } else {
                // It repeats what it is writing.
                for (index in size until size + count) output[index] = output[index - distance]
            }
            size += count
        }
    }

    private companion object {
        val LENGTH_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        val LENGTH_BITS = IntArray(29) { if (it < 8 || it == 28) 0 else it / 4 - 1 }
        val LENGTHS = IntArray(29) { if (it < 8) 3 + it else if (it == 28) 258 else 3 + ((4 + it % 4) shl LENGTH_BITS[it]) }
        val DISTANCE_BITS = IntArray(30) { if (it < 4) 0 else it / 2 - 1 }
        val DISTANCES = IntArray(30) { if (it < 4) 1 + it else 1 + ((2 + it % 2) shl DISTANCE_BITS[it]) }
        val FIXED_LITERALS =
            HuffmanCodes(IntArray(288) { if (it < 144) 8 else if (it < 256) 9 else if (it < 280) 7 else 8 }, 0, 288)
        val FIXED_DISTANCES = HuffmanCodes(IntArray(30) { 5 }, 0, 30)
    }
}
