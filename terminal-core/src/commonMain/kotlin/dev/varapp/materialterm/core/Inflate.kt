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
internal fun inflate(
    data: ByteArray,
    limit: Int,
    expected: Int = data.size,
    length: Int = data.size,
    offset: Int = 0,
): ByteArray {
    check(length >= 2 && data[offset].toInt() and 0x0F == 8 && data[offset + 1].toInt() and 0x20 == 0, "Not in the zlib format")
    return Inflater(data, offset + 2, offset + length, limit, expected.coerceIn(minOf(limit, 1024), limit)).run()
}

/**
 * Two-level Huffman lookup table packed into one [IntArray].
 *
 * Primary entries (indices `0 until 512`):
 * - `0`: invalid code
 * - bit 7 == 0: direct match `(symbol shl 8) or codeLength`
 * - bit 7 == 1: sub-table link `(subOffset shl 8) or (subBits shl 4) or SUBTABLE_FLAG`
 *
 * Sub-table entries store `(symbol shl 8) or totalCodeLength`, so decoding any 1..15-bit symbol takes at most two
 * array lookups.
 */
private object HuffmanTables {
    const val PRIMARY_BITS = 9
    const val PRIMARY_SIZE = 1 shl PRIMARY_BITS
    const val PRIMARY_MASK = PRIMARY_SIZE - 1
    const val SUBTABLE_FLAG = 0x80
    private const val MAX_LENGTH = 15

    fun build(lengths: IntArray, from: Int, count: Int): IntArray {
        val counts = IntArray(MAX_LENGTH + 1)
        var maxLen = 0
        for (i in 0 until count) {
            val len = lengths[from + i]
            if (len != 0) {
                counts[len]++
                if (len > maxLen) maxLen = len
            }
        }
        if (maxLen == 0) return IntArray(PRIMARY_SIZE)

        val offsets = IntArray(MAX_LENGTH + 2)
        var free = 1
        for (len in 1..MAX_LENGTH) {
            free = free * 2 - counts[len]
            check(free >= 0, "Too many codes")
            offsets[len + 1] = offsets[len] + counts[len]
        }
        val totalSymbols = offsets[MAX_LENGTH + 1]
        val symbols = IntArray(totalSymbols)
        for (sym in 0 until count) {
            val len = lengths[from + sym]
            if (len != 0) symbols[offsets[len]++] = sym
        }

        // First pass: assign reversed bit patterns and find how much space sub-tables need.
        val primaryLimit = minOf(maxLen, PRIMARY_BITS)
        val subMaxLen = if (maxLen > PRIMARY_BITS) IntArray(PRIMARY_SIZE) else null
        var code = 0
        var symIdx = 0
        val table = if (maxLen <= PRIMARY_BITS) {
            IntArray(PRIMARY_SIZE)
        } else {
            // Compute the maximum code length under each primary prefix to size sub-tables tightly.
            var scanCode = 0
            for (len in 1..PRIMARY_BITS) {
                scanCode = (scanCode + counts[len]) shl 1
            }
            for (len in PRIMARY_BITS + 1..maxLen) {
                repeat(counts[len]) {
                    val revPrefix = reverseBits(scanCode ushr (len - PRIMARY_BITS), PRIMARY_BITS)
                    if (len > subMaxLen!![revPrefix]) subMaxLen[revPrefix] = len
                    scanCode++
                }
                scanCode = scanCode shl 1
            }
            var extra = 0
            for (prefix in 0 until PRIMARY_SIZE) {
                val m = subMaxLen!![prefix]
                if (m > PRIMARY_BITS) extra += 1 shl (m - PRIMARY_BITS)
            }
            IntArray(PRIMARY_SIZE + extra)
        }

        // Fill primary entries for codes up to PRIMARY_BITS.
        for (len in 1..primaryLimit) {
            val step = 1 shl len
            repeat(counts[len]) {
                val entry = (symbols[symIdx++] shl 8) or len
                var bits = reverseBits(code, len)
                while (bits < PRIMARY_SIZE) {
                    table[bits] = entry
                    bits += step
                }
                code++
            }
            code = code shl 1
        }
        if (maxLen <= PRIMARY_BITS) return table

        // Allocate sub-table offsets in the primary table.
        var nextSub = PRIMARY_SIZE
        for (prefix in 0 until PRIMARY_SIZE) {
            val m = subMaxLen!![prefix]
            if (m > PRIMARY_BITS) {
                val subBits = m - PRIMARY_BITS
                table[prefix] = (nextSub shl 8) or (subBits shl 4) or SUBTABLE_FLAG
                nextSub += 1 shl subBits
            }
        }

        // Fill sub-table entries for codes longer than PRIMARY_BITS.
        for (len in PRIMARY_BITS + 1..maxLen) {
            val subLen = len - PRIMARY_BITS
            val step = 1 shl subLen
            repeat(counts[len]) {
                val revFull = reverseBits(code, len)
                val prefix = revFull and PRIMARY_MASK
                val link = table[prefix]
                val subOffset = link ushr 8
                val subSize = 1 shl ((link ushr 4) and 0x7)
                val entry = (symbols[symIdx++] shl 8) or len
                var sub = revFull ushr PRIMARY_BITS
                while (sub < subSize) {
                    table[subOffset + sub] = entry
                    sub += step
                }
                code++
            }
            code = code shl 1
        }
        return table
    }

    private fun reverseBits(code: Int, length: Int): Int {
        var c = code
        var r = 0
        for (i in 0 until length) {
            r = (r shl 1) or (c and 1)
            c = c ushr 1
        }
        return r
    }
}

private class Inflater(
    private val input: ByteArray,
    private var position: Int,
    private val inputEnd: Int,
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
            check(position < inputEnd + 8, "The data ends too early")
            val byte = if (position < inputEnd) input[position].toLong() and 0xFF else 0L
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

    private fun takeSymbol(table: IntArray): Int {
        if (bitCount < 15) fill()
        var entry = table[bits.toInt() and HuffmanTables.PRIMARY_MASK]
        if (entry and HuffmanTables.SUBTABLE_FLAG != 0) {
            val subMask = (1 shl ((entry ushr 4) and 0x7)) - 1
            entry = table[(entry ushr 8) + ((bits.toInt() ushr HuffmanTables.PRIMARY_BITS) and subMask)]
        }
        if (entry == 0) throw CorruptDataException("Unknown code")
        val len = entry and 0x1F
        bits = bits ushr len
        bitCount -= len
        return entry ushr 8
    }

    private fun grow(needed: Int): ByteArray {
        val next = maxOf(needed, (output.size * 2L).coerceAtMost(limit.toLong()).toInt())
        output = output.copyOf(next)
        return output
    }

    private fun copyStored() {
        take(bitCount and 7)
        val length = take(16)
        check(take(16) == length.inv() and 0xFFFF, "Wrong length")
        val start = position - bitCount / 8
        bits = 0
        bitCount = 0
        check(start + length <= inputEnd, "The data ends too early")
        val count = minOf(length, limit - size)
        if (size + count > output.size) grow(size + count)
        input.copyInto(output, size, start, start + count)
        size += count
        position = start + length
    }

    private fun decodeDynamic() {
        val literals = take(5) + 257
        val distances = take(5) + 1
        val lengths = IntArray(LENGTH_ORDER.size)
        repeat(take(4) + 4) { lengths[LENGTH_ORDER[it]] = take(3) }
        val lengthTable = HuffmanTables.build(lengths, 0, lengths.size)
        val all = IntArray(literals + distances)
        var index = 0
        while (index < all.size) {
            val symbol = takeSymbol(lengthTable)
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
        decode(HuffmanTables.build(all, 0, literals), HuffmanTables.build(all, literals, distances))
    }

    private fun decode(litTable: IntArray, distTable: IntArray) {
        val inp = input
        val inEnd = inputEnd
        val inFastEnd = inEnd - 4
        val lim = limit
        val lengthBase = LENGTHS
        val lengthExtra = LENGTH_BITS
        val distBase = DISTANCES
        val distExtra = DISTANCE_BITS

        var out = output
        var outSize = size
        var pos = position
        var b = bits
        var bc = bitCount

        while (outSize < lim) {
            if (bc < 15) {
                if (pos <= inFastEnd) {
                    val word = (inp[pos].toLong() and 0xFF) or
                        ((inp[pos + 1].toLong() and 0xFF) shl 8) or
                        ((inp[pos + 2].toLong() and 0xFF) shl 16) or
                        ((inp[pos + 3].toLong() and 0xFF) shl 24)
                    b = b or (word shl bc)
                    pos += 4
                    bc += 32
                } else {
                    while (bc <= 48) {
                        check(pos < inEnd + 8, "The data ends too early")
                        val byte = if (pos < inEnd) inp[pos].toLong() and 0xFF else 0L
                        pos++
                        b = b or (byte shl bc)
                        bc += 8
                    }
                }
            }

            var entry = litTable[b.toInt() and HuffmanTables.PRIMARY_MASK]
            if (entry and HuffmanTables.SUBTABLE_FLAG != 0) {
                val subMask = (1 shl ((entry ushr 4) and 0x7)) - 1
                entry = litTable[(entry ushr 8) + ((b.toInt() ushr HuffmanTables.PRIMARY_BITS) and subMask)]
            }
            if (entry == 0) throw CorruptDataException("Unknown code")
            val litLen = entry and 0x1F
            b = b ushr litLen
            bc -= litLen
            val symbol = entry ushr 8

            if (symbol < 256) {
                if (outSize >= out.size) out = grow(outSize + 1)
                out[outSize++] = symbol.toByte()
                continue
            }
            if (symbol == 256) break
            check(symbol <= 285, "Unknown length")

            val lenIdx = symbol - 257
            val extraLen = lengthExtra[lenIdx]
            if (bc < extraLen + 15) {
                if (pos <= inFastEnd) {
                    val word = (inp[pos].toLong() and 0xFF) or
                        ((inp[pos + 1].toLong() and 0xFF) shl 8) or
                        ((inp[pos + 2].toLong() and 0xFF) shl 16) or
                        ((inp[pos + 3].toLong() and 0xFF) shl 24)
                    b = b or (word shl bc)
                    pos += 4
                    bc += 32
                } else {
                    while (bc <= 48) {
                        check(pos < inEnd + 8, "The data ends too early")
                        val byte = if (pos < inEnd) inp[pos].toLong() and 0xFF else 0L
                        pos++
                        b = b or (byte shl bc)
                        bc += 8
                    }
                }
            }
            val length = lengthBase[lenIdx] + (b.toInt() and ((1 shl extraLen) - 1))
            b = b ushr extraLen
            bc -= extraLen

            var dEntry = distTable[b.toInt() and HuffmanTables.PRIMARY_MASK]
            if (dEntry and HuffmanTables.SUBTABLE_FLAG != 0) {
                val subMask = (1 shl ((dEntry ushr 4) and 0x7)) - 1
                dEntry = distTable[(dEntry ushr 8) + ((b.toInt() ushr HuffmanTables.PRIMARY_BITS) and subMask)]
            }
            if (dEntry == 0) throw CorruptDataException("Unknown code")
            val distLen = dEntry and 0x1F
            b = b ushr distLen
            bc -= distLen
            val distanceSymbol = dEntry ushr 8
            check(distanceSymbol < 30, "Unknown distance")

            val extraDist = distExtra[distanceSymbol]
            if (bc < extraDist) {
                if (pos <= inFastEnd) {
                    val word = (inp[pos].toLong() and 0xFF) or
                        ((inp[pos + 1].toLong() and 0xFF) shl 8) or
                        ((inp[pos + 2].toLong() and 0xFF) shl 16) or
                        ((inp[pos + 3].toLong() and 0xFF) shl 24)
                    b = b or (word shl bc)
                    pos += 4
                    bc += 32
                } else {
                    while (bc <= 48) {
                        check(pos < inEnd + 8, "The data ends too early")
                        val byte = if (pos < inEnd) inp[pos].toLong() and 0xFF else 0L
                        pos++
                        b = b or (byte shl bc)
                        bc += 8
                    }
                }
            }
            val distance = distBase[distanceSymbol] + (b.toInt() and ((1 shl extraDist) - 1))
            b = b ushr extraDist
            bc -= extraDist
            check(distance <= outSize, "Too far back")

            val count = minOf(length, lim - outSize)
            if (outSize + count > out.size) out = grow(outSize + count)
            if (distance >= count) {
                out.copyInto(out, outSize, outSize - distance, outSize - distance + count)
            } else if (distance == 1) {
                out.fill(out[outSize - 1], outSize, outSize + count)
            } else {
                var written = 0
                val srcStart = outSize - distance
                while (written < count) {
                    val chunk = minOf(distance, count - written)
                    out.copyInto(out, outSize + written, srcStart, srcStart + chunk)
                    written += chunk
                }
            }
            outSize += count
        }

        // Reject streams that over-consumed past the input buffer.
        check(pos - (bc ushr 3) <= inEnd, "The data ends too early")
        output = out
        size = outSize
        position = pos
        bits = b
        bitCount = bc
    }

    private companion object {
        val LENGTH_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        val LENGTH_BITS = IntArray(29) { if (it < 8 || it == 28) 0 else it / 4 - 1 }
        val LENGTHS = IntArray(29) { if (it < 8) 3 + it else if (it == 28) 258 else 3 + ((4 + it % 4) shl LENGTH_BITS[it]) }
        val DISTANCE_BITS = IntArray(30) { if (it < 4) 0 else it / 2 - 1 }
        val DISTANCES = IntArray(30) { if (it < 4) 1 + it else 1 + ((2 + it % 2) shl DISTANCE_BITS[it]) }
        val FIXED_LITERALS =
            HuffmanTables.build(IntArray(288) { if (it < 144) 8 else if (it < 256) 9 else if (it < 280) 7 else 8 }, 0, 288)
        val FIXED_DISTANCES = HuffmanTables.build(IntArray(30) { 5 }, 0, 30)
    }
}
