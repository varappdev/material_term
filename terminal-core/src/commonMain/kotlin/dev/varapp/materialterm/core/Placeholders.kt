package dev.varapp.materialterm.core

/** Programs write this character where a part of an image should be, so that others can move it like text. */
const val IMAGE_PLACEHOLDER = 0x10EEEE

/** A row of placeholders next to each other that show neighbouring cells of an image. */
internal class PlaceholderRun(
    val imageId: Long,
    /** 0 if it doesn't matter. */
    val placementId: Long,
    val column: Int,
    val imageRow: Int,
    val imageColumn: Int,
) {
    var length = 1
}

/** The colour of the text is the number of the image, and marks above say which cell of it to show. */
internal fun TerminalLine.placeholders(): List<PlaceholderRun> {
    var runs: ArrayList<PlaceholderRun>? = null
    var last: PlaceholderRun? = null
    val cps = codePoints
    val cls = clusters
    val len = length
    for (column in 0 until len) {
        if (cps[column] != IMAGE_PLACEHOLDER) {
            last = null
            continue
        }
        val color = styleAt(column).foreground.value.toLong()
        val placement = underlineColorAt(column).value.toLong()
        var row = -1
        var imageColumn = -1
        var highByte = -1
        val text = cls?.get(column)
        if (text != null) {
            // After the placeholder, which takes two UTF-16 code units.
            var index = 2
            var found = 0
            while (index < text.length && found < 3) {
                val first = text[index++]
                val codePoint = if (first.isHighSurrogate() && index < text.length) {
                    0x10000 + ((first.code - 0xD800) shl 10) + (text[index++].code - 0xDC00)
                } else {
                    first.code
                }
                val value = markIndex(codePoint)
                if (value >= 0) {
                    when (found++) {
                        0 -> row = value
                        1 -> imageColumn = value
                        else -> highByte = value
                    }
                }
            }
        }
        // What is missing follows from the cell on the left.
        val prev = last
        if (prev != null && prev.imageId and 0xFFFFFF == color && prev.placementId == placement &&
            (row < 0 || row == prev.imageRow) &&
            (imageColumn < 0 || imageColumn == prev.imageColumn + prev.length) &&
            (highByte < 0 || highByte.toLong() == prev.imageId shr 24)
        ) {
            prev.length++
            continue
        }
        val run = PlaceholderRun(
            color or (highByte.coerceAtLeast(0).toLong() shl 24),
            placement,
            column,
            row.coerceAtLeast(0),
            imageColumn.coerceAtLeast(0),
        )
        last = run
        if (runs == null) runs = ArrayList()
        runs += run
    }
    return runs ?: emptyList()
}

private fun markIndex(codePoint: Int): Int {
    var low = 0
    var high = MARK_COUNT - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val start = MARK_STARTS[mid]
        if (codePoint < start) {
            high = mid - 1
        } else if (codePoint > MARK_ENDS[mid]) {
            low = mid + 1
        } else {
            return MARK_OFFSETS[mid] + (codePoint - start)
        }
    }
    return -1
}

/** From https://github.com/kovidgoyal/kitty/blob/master/gen/rowcolumn-diacritics.txt, as sorted ranges. */
private val MARK_RANGES = intArrayOf(
    0x305, 0x305, 0x30D, 0x30E, 0x310, 0x310, 0x312, 0x312, 0x33D, 0x33F, 0x346, 0x346,
    0x34A, 0x34C, 0x350, 0x352, 0x357, 0x357, 0x35B, 0x35B, 0x363, 0x36F, 0x483, 0x487,
    0x592, 0x595, 0x597, 0x599, 0x59C, 0x5A1, 0x5A8, 0x5A9, 0x5AB, 0x5AC, 0x5AF, 0x5AF,
    0x5C4, 0x5C4, 0x610, 0x617, 0x657, 0x65B, 0x65D, 0x65E, 0x6D6, 0x6DC, 0x6DF, 0x6E2,
    0x6E4, 0x6E4, 0x6E7, 0x6E8, 0x6EB, 0x6EC, 0x730, 0x730, 0x732, 0x733, 0x735, 0x736,
    0x73A, 0x73A, 0x73D, 0x73D, 0x73F, 0x741, 0x743, 0x743, 0x745, 0x745, 0x747, 0x747,
    0x749, 0x74A, 0x7EB, 0x7F1, 0x7F3, 0x7F3, 0x816, 0x819, 0x81B, 0x823, 0x825, 0x827,
    0x829, 0x82D, 0x951, 0x951, 0x953, 0x954, 0xF82, 0xF83, 0xF86, 0xF87, 0x135D, 0x135F,
    0x17DD, 0x17DD, 0x193A, 0x193A, 0x1A17, 0x1A17, 0x1A75, 0x1A7C, 0x1B6B, 0x1B6B, 0x1B6D, 0x1B73,
    0x1CD0, 0x1CD2, 0x1CDA, 0x1CDB, 0x1CE0, 0x1CE0, 0x1DC0, 0x1DC1, 0x1DC3, 0x1DC9, 0x1DCB, 0x1DCC,
    0x1DD1, 0x1DE6, 0x1DFE, 0x1DFE, 0x20D0, 0x20D1, 0x20D4, 0x20D7, 0x20DB, 0x20DC, 0x20E1, 0x20E1,
    0x20E7, 0x20E7, 0x20E9, 0x20E9, 0x20F0, 0x20F0, 0x2CEF, 0x2CF1, 0x2DE0, 0x2DFF, 0xA66F, 0xA66F,
    0xA67C, 0xA67D, 0xA6F0, 0xA6F1, 0xA8E0, 0xA8F1, 0xAAB0, 0xAAB0, 0xAAB2, 0xAAB3, 0xAAB7, 0xAAB8,
    0xAABE, 0xAABF, 0xAAC1, 0xAAC1, 0xFE20, 0xFE26, 0x10A0F, 0x10A0F, 0x10A38, 0x10A38, 0x1D185, 0x1D189,
    0x1D1AA, 0x1D1AD, 0x1D242, 0x1D244,
)

private val MARK_COUNT = MARK_RANGES.size / 2
private val MARK_STARTS = IntArray(MARK_COUNT) { MARK_RANGES[it * 2] }
private val MARK_ENDS = IntArray(MARK_COUNT) { MARK_RANGES[it * 2 + 1] }
private val MARK_OFFSETS = IntArray(MARK_COUNT).also { offsets ->
    var acc = 0
    for (i in 0 until MARK_COUNT) {
        offsets[i] = acc
        acc += MARK_ENDS[i] - MARK_STARTS[i] + 1
    }
}
