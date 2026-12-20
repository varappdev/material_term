package dev.varapp.materialterm.core

internal const val EMOJI_VARIATION = 0xFE0F
private const val ZERO_WIDTH_NON_JOINER = 0x200C
private const val ZERO_WIDTH_JOINER = 0x200D
internal val FLAG_LETTERS = 0x1F1E6..0x1F1FF

/**
 * Whether [next], which has a width of its own, still belongs to the character before it. That is [first], or
 * [cluster] if it already has several code points. These are the rules of Unicode (UAX #29), except that the few letters which join the one after them don't. They would cost every ASCII
 * character a look at the cell before it.
 */
internal fun joins(first: Int, cluster: String?, next: Int): Boolean {
    // Most of what isn't ASCII: European letters, lines, blocks, and Chinese and Japanese letters.
    if (next < 0x900 || next in 0x2500..0x259F || next in 0x3400..0x9FFF) return false
    if (next in FLAG_LETTERS) return cluster == null && first in FLAG_LETTERS
    if (JOINING_RANGES.containsInRange(next)) return true
    val syllable = syllablePart(next)
    if (syllable != SyllablePart.None) return syllable.joins(syllablePart(cluster?.lastCodePoint() ?: first))
    // The rest takes something invisible in between.
    if (cluster == null) return false
    if (cluster.last().code == ZERO_WIDTH_JOINER && PICTOGRAPH_RANGES.containsInRange(next)) return endsWithPictograph(cluster)
    return CONSONANT_RANGES.containsInRange(next) && endsWithLinkedConsonant(cluster)
}

/** Whether there is a pictograph in front of the joiner at the end. */
private fun endsWithPictograph(text: String): Boolean {
    text.dropLast(1).forEachCodePointFromEnd { codePoint ->
        if (PICTOGRAPH_RANGES.containsInRange(codePoint)) return true
        if (!isExtending(codePoint)) return false
    }
    return false
}

private fun endsWithLinkedConsonant(text: String): Boolean {
    var isLinked = false
    text.forEachCodePointFromEnd { codePoint ->
        when {
            LINKER_RANGES.containsInRange(codePoint) -> isLinked = true
            CONSONANT_RANGES.containsInRange(codePoint) -> return isLinked
            codePoint == ZERO_WIDTH_NON_JOINER || !isExtending(codePoint) -> return false
        }
    }
    return false
}

private fun isExtending(codePoint: Int) = cellWidth(codePoint) == 0 || JOINING_RANGES.containsInRange(codePoint)

/** What a Korean syllable consists of. Some code points are already two or all three of its parts. */
private enum class SyllablePart {
    None, Initial, Vowel, Final, InitialAndVowel, Whole;

    fun joins(before: SyllablePart) = when (this) {
        None -> false
        Initial, InitialAndVowel, Whole -> before == Initial
        Vowel -> before == Initial || before == Vowel || before == InitialAndVowel
        Final -> before != None && before != Initial
    }
}

private fun syllablePart(codePoint: Int): SyllablePart = when (codePoint) {
    in 0x1100..0x115F, in 0xA960..0xA97C -> SyllablePart.Initial
    in 0x1160..0x11A7, in 0xD7B0..0xD7C6 -> SyllablePart.Vowel
    in 0x11A8..0x11FF, in 0xD7CB..0xD7FB -> SyllablePart.Final
    in 0xAC00..0xD7A3 -> if ((codePoint - 0xAC00) % 28 == 0) SyllablePart.InitialAndVowel else SyllablePart.Whole
    else -> SyllablePart.None
}

private fun String.lastCodePoint(): Int {
    forEachCodePointFromEnd { return it }
    return 0
}

private inline fun String.forEachCodePointFromEnd(action: (Int) -> Unit) {
    var index = length
    while (index > 0) {
        val low = this[--index]
        val isPair = low.isLowSurrogate() && index > 0 && this[index - 1].isHighSurrogate()
        action(if (isPair) codePointOf(this[--index], low) else low.code)
    }
}

internal inline fun String.forEachCodePoint(action: (Int) -> Unit) {
    var index = 0
    while (index < length) {
        val high = this[index++]
        val isPair = high.isHighSurrogate() && index < length && this[index].isLowSurrogate()
        action(if (isPair) codePointOf(high, this[index++]) else high.code)
    }
}

private fun codePointOf(high: Char, low: Char) = 0x10000 + ((high.code - 0xD800) shl 10) + (low.code - 0xDC00)
