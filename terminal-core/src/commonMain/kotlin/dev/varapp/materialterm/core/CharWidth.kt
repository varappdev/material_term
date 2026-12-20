package dev.varapp.materialterm.core

/** How many cells a code point takes: 0 if it joins the character before it, otherwise 1 or 2. */
internal fun cellWidth(codePoint: Int): Int = when {
    // ASCII, Latin, and box-drawing / block elements are all single-width.
    codePoint < 0x300 || codePoint in 0x2400..0x25FC -> 1
    ZERO_WIDTH_RANGES.containsInRange(codePoint) -> 0
    WIDE_RANGES.containsInRange(codePoint) -> 2
    else -> 1
}

internal fun IntArray.containsInRange(codePoint: Int): Boolean {
    var low = 0
    var high = size / 2 - 1
    while (low <= high) {
        val middle = (low + high) ushr 1
        when {
            codePoint < this[middle * 2] -> high = middle - 1
            codePoint > this[middle * 2 + 1] -> low = middle + 1
            else -> return true
        }
    }
    return false
}

// The JVM's StringBuilder has this as a member, which wins there, but common Kotlin hasn't.
@Suppress("unused")
internal fun StringBuilder.appendCodePoint(codePoint: Int): StringBuilder =
    if (codePoint < 0x10000) {
        append(codePoint.toChar())
    } else {
        append((0xD800 + ((codePoint - 0x10000) shr 10)).toChar())
        append((0xDC00 + ((codePoint - 0x10000) and 0x3FF)).toChar())
    }
