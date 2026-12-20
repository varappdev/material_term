package dev.varapp.materialterm.ui

import dev.varapp.materialterm.core.TerminalFrame

/** Columns of a row in the frame. */
internal data class CellRange(val row: Int, val from: Int, val to: Int)

/** [isHidden] tells that the text of the link is something else than [uri]. */
internal data class VisibleLink(val uri: String, val cells: List<CellRange>, val isHidden: Boolean)

/** The link at that cell: one that the program has made, or an address in the text. */
internal fun TerminalFrame.linkAt(column: Int, row: Int): VisibleLink? {
    val link = lines.getOrNull(row)?.linkAt(column) ?: return addressAt(column, row)
    if (!isOpenable(link.uri)) return null
    val cells = lines.flatMapIndexed { index, line ->
        ranges(index, (0 until line.length).filter { line.linkAt(it) == link })
    }
    return VisibleLink(link.uri, cells, isHidden = true)
}

private fun TerminalFrame.addressAt(column: Int, row: Int): VisibleLink? {
    val clicked = lines.getOrNull(row) ?: return null
    if (clicked.textAt(column).isBlank() && !clicked.isWideTail(column)) return null
    // A long address goes on in the next row.
    var first = row
    while (first > 0 && lines[first - 1].wrapped) first--
    var last = row
    while (last < lines.lastIndex && lines[last].wrapped) last++

    val text = StringBuilder()
    /** The cell of each character in the text. */
    val cells = ArrayList<Pair<Int, Int>>()
    for (index in first..last) {
        val line = lines[index]
        for (cell in 0 until line.length) {
            if (line.isWideTail(cell)) continue
            val character = line.textAt(cell).ifEmpty { " " }
            text.append(character)
            repeat(character.length) { cells += index to cell }
        }
    }
    val target = row to if (clicked.isWideTail(column)) column - 1 else column
    for (match in ADDRESS.findAll(text)) {
        val uri = withoutPunctuation(match.value)
        val covered = cells.subList(match.range.first, match.range.first + uri.length)
        if (target !in covered) continue
        val rows = covered.groupBy({ it.first }, { it.second })
        return VisibleLink(uri, rows.flatMap { [index, columns] -> ranges(index, columns.distinct()) }, isHidden = false)
    }
    return null
}

/** Joins ascending columns that are next to each other. */
private fun ranges(row: Int, columns: List<Int>): List<CellRange> {
    val ranges = ArrayList<CellRange>()
    for (column in columns) {
        val last = ranges.lastOrNull()
        if (last?.to == column) ranges[ranges.lastIndex] = last.copy(to = column + 1) else ranges += CellRange(row, column, column + 1)
    }
    return ranges
}

/** Cuts off what belongs to the sentence around the address, such as a full stop or a closing bracket. */
private fun withoutPunctuation(address: String): String {
    var end = address.length
    while (end > 0) {
        val last = address[end - 1]
        val opening = when (last) {
            ')' -> '('
            ']' -> '['
            '}' -> '{'
            else -> null
        }
        val isExtra = if (opening == null) {
            last in ".,;:!?'*"
        } else {
            val text = address.take(end)
            text.count { it == last } > text.count { it == opening }
        }
        if (!isExtra) break
        end--
    }
    return address.take(end)
}

/** Other schemes may start any program on the computer, and the links come from whoever wrote the text. */
private fun isOpenable(uri: String) = uri.substringBefore(':', "").lowercase() in setOf("http", "https", "mailto", "file")

private val ADDRESS = Regex("""\b(?:https?://|file://|mailto:)[^\s<>"`\\^|\u2500-\u259F]+""", RegexOption.IGNORE_CASE)
