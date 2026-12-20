package dev.varapp.materialterm.core

import kotlin.io.encoding.Base64
import kotlin.math.roundToInt
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Enough for several images that fill a large screen. */
internal const val DEFAULT_MAX_IMAGE_BYTES = 320L * 1024 * 1024

/**
 * The images of the main or the alternate screen. Programs send, show and delete them with the protocol of
 * https://sw.kovidgoyal.net/kitty/graphics-protocol/.
 */
internal class Graphics(private val host: Host) {
    interface Host {
        /** No more memory than this for images. */
        val maxImageBytes: Long
        val timeSource: TimeSource.WithComparableMarks
        fun reply(text: String)
        fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int): ByteArray?
    }

    /** Where the screen and its cursor are when a command comes. */
    class Site(val screenLine: Long, val firstLine: Long, val row: Int, val column: Int, val size: TerminalSize)

    /** How many cells something takes. */
    class Extent(val columns: Int, val rows: Int)

    class Placement(
        val image: StoredImage,
        /** 0 if the program didn't give it one. */
        val id: Long,
        val source: PixelRect,
        /** Where it starts in its first cell, in pixels. */
        val offsetX: Int,
        val offsetY: Int,
        /** How many cells to scale it to, or 0 if that follows from the rest. */
        val columns: Int,
        val rows: Int,
        val z: Int,
        /** Isn't anywhere itself, but tells how to draw placeholders. */
        val isVirtual: Boolean,
        /** Where it starts. Counts like [TextPosition], or from the parent if there is one. */
        var line: Long,
        var column: Int,
        var parent: Placement? = null,
    ) {
        /** How many rows at its top and bottom have left the scrolling region. */
        var hiddenAbove = 0
        var hiddenBelow = 0

        /** Moves with the text. */
        val isAnchored get() = !isVirtual && parent == null

        /** Where the image goes, from the top left corner of the first cell. */
        fun target(size: TerminalSize): PixelRect {
            val cellWidth = size.pixelsPerColumn
            val cellHeight = size.pixelsPerRow
            val x = offsetX.coerceAtMost(cellWidth - 1)
            val y = offsetY.coerceAtMost(cellHeight - 1)
            val boxWidth = (columns * cellWidth - x).coerceAtLeast(1)
            val boxHeight = (rows * cellHeight - y).coerceAtLeast(1)
            fun scaled(length: Int, numerator: Int, denominator: Int) =
                (length.toDouble() * numerator / denominator).roundToInt().coerceIn(1, MAX_TARGET)
            return when {
                columns == 0 && rows == 0 -> PixelRect(x, y, source.width, source.height)
                rows == 0 -> PixelRect(x, y, boxWidth, scaled(boxWidth, source.height, source.width))
                columns == 0 -> PixelRect(x, y, scaled(boxHeight, source.width, source.height), boxHeight)
                else -> {
                    val width = minOf(boxWidth, scaled(boxHeight, source.width, source.height))
                    val height = minOf(boxHeight, scaled(boxWidth, source.height, source.width))
                    PixelRect(x + (boxWidth - width) / 2, y + (boxHeight - height) / 2, width, height)
                }
            }
        }

        fun extent(size: TerminalSize): Extent {
            val target = target(size)
            return Extent(
                if (columns > 0) columns else (target.x + target.width + size.pixelsPerColumn - 1) / size.pixelsPerColumn,
                if (rows > 0) rows else (target.y + target.height + size.pixelsPerRow - 1) / size.pixelsPerRow,
            )
        }
    }

    /** An image of which more parts are to come. */
    private class Upload(val command: GraphicsCommand) {
        var data = ByteArray(0)
        var size = 0
        var quiet = command.long('q')
        var error: GraphicsException? = null
    }

    private class GraphicsException(val code: String, message: String) : Exception(message)

    private val images = ArrayList<StoredImage>()
    private val placements = ArrayList<Placement>()
    private var upload: Upload? = null
    private var nextId = FIRST_OWN_ID

    /** Does what the [command] says. Returns how far that moves the cursor, or null if it stays. */
    fun execute(bytes: ByteArray, start: Int, end: Int, site: Site): Extent? {
        val command = GraphicsCommand.parse(bytes, start, end) ?: return null
        val action = command.char('a', 't')
        if (action == 'q' && command.has('e')) {
            if (command.long('i') != 0L && command.long('q') == 0L) send(command, command.long('i'), supportedKeys(command))
            return null
        }
        removeForgotten(site)
        when (action) {
            't', 'T', 'q', 'f' -> return receive(command, bytes, end, site)
            'd' -> {
                upload = null
                delete(command, site)
            }
            'p' -> {
                var moved: Extent? = null
                answer(command) { moved = place(command, find(command), site) }
                return moved
            }
            'a' -> answer(command, onlyErrors = true) { control(command, find(command)) }
            'c' -> answer(command) { compose(command, find(command)) }
            // No program gets to know the images of others.
            'r' -> answer(command) { fail("EPERM", "Reading images is not allowed") }
        }
        return null
    }

    // Replies

    /** Tells the program how [block] went. */
    private inline fun answer(
        command: GraphicsCommand,
        quiet: Long = command.long('q'),
        id: Long = command.long('i'),
        onlyErrors: Boolean = false,
        block: () -> Unit,
    ) {
        try {
            if (command.long('i') != 0L && command.long('I') != 0L) fail("EINVAL", "Both an image id and an image number")
            block()
            if (quiet == 0L && !onlyErrors) send(command, id, OK)
        } catch (e: GraphicsException) {
            if (quiet < 2) send(command, id, "${e.code}:${e.message}")
        }
    }

    private fun send(command: GraphicsCommand, id: Long, text: String) {
        val number = command.long('I')
        if (id == 0L && number == 0L) return
        val keys = buildList {
            if (id != 0L) add("i=$id")
            if (number != 0L) add("I=$number")
            if (!command.has('e')) {
                if (command.long('p') != 0L) add("p=${command.long('p')}")
                if (command.char('a', 't') == 'f' && command.long('r') != 0L) add("r=${command.long('r')}")
            }
        }
        val separator = if (text.startsWith(",")) "" else ";"
        host.reply("\u001B_G${keys.joinToString(",")}$separator$text\u001B\\")
    }

    private fun fail(code: String, message: String): Nothing = throw GraphicsException(code, message)

    /** Which of the keys mean something for the action that the program asks about. */
    private fun supportedKeys(command: GraphicsCommand): String {
        val action = command.char('e', ' ')
        val known = SUPPORTED_KEYS[action] ?: return OK
        val keys = command.keys.filter { key ->
            val value = command.long(key)
            key in known && when (key) {
                'f' -> value in FORMATS && (action != 'f' || value != 8L && value != 16L)
                't' -> command.char(key, ' ') in "dfts"
                'o' -> command.char(key, ' ') == 'z'
                'd' -> command.char(key, ' ').lowercaseChar() in "acfinpqrxyz"
                'U', 'C', 'N' -> value == 1L
                'X' -> action != 'f' || value == 1L
                's' -> if (action == 'a') value <= 3 else value <= MAX_SIDE
                'v' -> action == 'a' || value <= MAX_SIDE
                else -> true
            }
        }
        return (listOf("e=$action") + keys.map(command::text)).joinToString(",", prefix = ",", postfix = ";$OK")
    }

    // Receiving

    private fun receive(command: GraphicsCommand, bytes: ByteArray, end: Int, site: Site): Extent? {
        val unfinished = upload
        // Anything else is new. The program before may have ended in the middle of its image.
        val continues = unfinished != null && CONTENT_KEYS.none(command::has) &&
            (!command.has('a') || command.char('a', 't') == unfinished.command.char('a', 't'))
        val upload = if (continues) unfinished else Upload(command)
        if (command.has('q')) upload.quiet = command.long('q')
        append(upload, bytes, command.dataStart, end)
        if (command.long('m') == 1L) {
            this.upload = upload
            return null
        }
        this.upload = null
        return finish(upload, site)
    }

    private fun append(upload: Upload, bytes: ByteArray, start: Int, end: Int) {
        if (upload.error != null) return
        val needed = upload.size + (end - start) / 4 * 3 + 3
        if (needed > minOf(host.maxImageBytes, MAX_DATA)) {
            upload.error = GraphicsException("EFBIG", "Too much data")
            upload.data = ByteArray(0)
            return
        }
        // Most images come in many parts.
        if (needed > upload.data.size) upload.data = upload.data.copyOf(if (upload.size == 0) needed else needed * 2)
        try {
            upload.size += BASE64.decodeIntoByteArray(bytes, upload.data, upload.size, start, end)
        } catch (_: IllegalArgumentException) {
            upload.error = GraphicsException("EINVAL", "The data is not in base64")
        }
    }

    private fun finish(upload: Upload, site: Site): Extent? {
        val command = upload.command
        val action = command.char('a', 't')
        val number = command.long('I')
        // The program learns from the reply which one it is.
        val id = if (number != 0L && command.long('i') == 0L && action != 'q') {
            if (action == 'f') images.lastOrNull { it.number == number }?.id ?: 0 else freeId()
        } else {
            command.long('i')
        }
        var moved: Extent? = null
        answer(command, upload.quiet, id) {
            upload.error?.let { throw it }
            when (action) {
                'q' -> load(upload)
                'f' -> addFrame(command, find(command), load(upload))
                else -> {
                    val loaded = load(upload)
                    if (id != 0L) remove(images.filter { it.id == id })
                    if (id != 0L || action == 'T') {
                        val image = StoredImage(id, number, loaded.width, loaded.height, loaded.content)
                        images += image
                        makeRoom(image)
                        if (action == 'T') {
                            try {
                                moved = place(command, image, site)
                            } finally {
                                if (id == 0L) removeUnused(setOf(image))
                            }
                        }
                    }
                }
            }
        }
        return moved
    }

    private fun freeId(): Long {
        while (images.any { it.id == nextId }) nextId++
        return nextId++
    }

    private class Loaded(val width: Int, val height: Int, val content: ImageContent)

    private fun load(upload: Upload): Loaded {
        val location = when (upload.command.char('t', 'd')) {
            'd' -> null
            'f' -> ImageLocation.File
            't' -> ImageLocation.TemporaryFile
            's' -> ImageLocation.SharedMemory
            else -> fail("EINVAL", "Unknown transmission medium")
        }
        return try {
            decode(upload, location)
        } catch (e: CorruptDataException) {
            if (location != null) failToRead() else fail("EBADPNG".takeIf { upload.command.long('f') == 100L } ?: "EINVAL", e.message!!)
        }
    }

    /** All failures are the same, because the program may be on another computer and must not learn about the files here. */
    private fun failToRead(): Nothing = fail("EBADF", "Failed to read image file")

    private fun decode(upload: Upload, location: ImageLocation?): Loaded {
        val command = upload.command
        val format = if (command.has('f')) command.long('f') else 32L
        val isCompressed = command.has('o')
        if (isCompressed && command.char('o', ' ') != 'z') fail("EINVAL", "Unknown compression")
        if (format !in FORMATS) fail("EINVAL", "Unknown format")
        val isPng = format == 100L
        val width = command.int('s')
        val height = command.int('v')
        val maxPixels = (host.maxImageBytes / 4).coerceAtMost(MAX_PIXELS).toInt()
        if (!isPng && (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || width.toLong() * height > maxPixels)) {
            fail("EINVAL", "The width or height is missing or too large")
        }
        val bytesPerPixel = format.toInt() / 8
        val size = if (isPng) minOf(host.maxImageBytes, MAX_DATA).toInt() else width * height * bytesPerPixel

        var data = if (upload.size == upload.data.size) upload.data else upload.data.copyOf(upload.size)
        if (location != null) {
            val length = command.int('S')
            val maxLength = if (length > 0) minOf(length.toLong(), MAX_DATA).toInt() else if (isCompressed) MAX_DATA.toInt() else size
            data = host.readImage(location, data.decodeToString(), command.long('O'), maxLength) ?: failToRead()
            if (data.size < length) failToRead()
        }
        if (isCompressed) data = inflate(data, size, if (isPng) command.int('S') else size)
        if (isPng) {
            val pixels = decodePng(data, MAX_SIDE, maxPixels)
            return Loaded(pixels.width, pixels.height, FrameContent(pixels))
        }
        if (data.size < size) if (location != null) failToRead() else fail("ENODATA", "Expected $size bytes, got ${data.size}")
        return Loaded(width, height, content(data, width, height, bytesPerPixel))
    }

    private fun content(data: ByteArray, width: Int, height: Int, bytesPerPixel: Int): ImageContent {
        if (bytesPerPixel <= 2) return IndexedContent(data, hasAlpha = bytesPerPixel == 2)
        fun byte(index: Int) = data[index].toInt() and 0xFF
        val argb = IntArray(width * height)
        var index = 0
        for (pixel in argb.indices) {
            val alpha = if (bytesPerPixel == 4) byte(index + 3) else 0xFF
            argb[pixel] = (alpha shl 24) or (byte(index) shl 16) or (byte(index + 1) shl 8) or byte(index + 2)
            index += bytesPerPixel
        }
        return FrameContent(Pixels(width, height, argb))
    }

    private fun find(command: GraphicsCommand): StoredImage = findOrNull(command) ?: fail("ENOENT", "There is no such image")

    private fun findOrNull(command: GraphicsCommand): StoredImage? {
        val id = command.long('i')
        val number = command.long('I')
        // Of several with the same number, the newest counts.
        return images.lastOrNull { if (id != 0L) it.id == id else number != 0L && it.number == number }
    }

    /** Forgets the oldest images if there isn't enough memory, and first those that aren't shown. */
    private fun makeRoom(newest: StoredImage) {
        var bytes = images.sumOf { it.bytes }
        if (bytes <= host.maxImageBytes) return
        val placed = placements.mapTo(HashSet()) { it.image }
        val removed = images.filter { it !== newest }.sortedBy { it in placed }.takeWhile {
            (bytes > host.maxImageBytes).also { isNeeded -> if (isNeeded) bytes -= it.bytes }
        }
        remove(removed)
    }

    // Showing

    private fun place(command: GraphicsCommand, image: StoredImage, site: Site): Extent? {
        val isVirtual = command.long('U') == 1L
        val x = minOf(command.int('x'), image.width)
        val y = minOf(command.int('y'), image.height)
        val width = minOf(command.int('w').takeIf { it > 0 } ?: image.width, image.width - x)
        val height = minOf(command.int('h').takeIf { it > 0 } ?: image.height, image.height - y)
        if (width == 0 || height == 0) fail("EINVAL", "That part is outside of the image")

        val id = if (image.id != 0L) command.long('p') else 0L
        val old = if (id != 0L) placements.firstOrNull { it.image === image && it.id == id } else null
        val parent = if (command.long('P') != 0L) findParent(command) else null
        if (parent != null) {
            if (isVirtual) fail("EINVAL", "A virtual placement can't have a parent")
            val ancestors = generateSequence(parent) { it.parent }
            if (old != null && ancestors.any { it === old }) fail("ECYCLE", "The placement would be its own ancestor")
            if (ancestors.count() >= MAX_ANCESTORS) fail("ETOODEEP", "Too many ancestors")
        }
        val placement = Placement(
            image,
            id,
            PixelRect(x, y, width, height),
            command.int('X'),
            command.int('Y'),
            command.int('c').coerceAtMost(MAX_CELLS),
            command.int('r').coerceAtMost(MAX_CELLS),
            command.long('z').toInt(),
            isVirtual,
            line = if (parent != null) command.long('V') else site.screenLine + site.row,
            column = if (parent != null) command.int('H') else site.column,
            parent,
        )
        if (old != null) {
            for (child in placements) if (child.parent === old) child.parent = placement
            placements[placements.indexOf(old)] = placement
        } else {
            placements += placement
            if (placements.size > MAX_PLACEMENTS) removePlacements(setOf(placements.first()))
        }
        return placement.extent(site.size).takeIf { placement.isAnchored && command.long('C') != 1L }
    }

    private fun findParent(command: GraphicsCommand): Placement {
        val image = command.long('P')
        val id = command.long('Q')
        return placements.firstOrNull { it.image.id == image && (id == 0L || it.id == id) }
            ?: fail("ENOPARENT", "There is no such parent")
    }

    /** What is in view, from the lowest to the highest. */
    fun visible(topLine: Long, site: Site, lines: List<TerminalLine>, colors: ImageColors): List<ImagePlacement> {
        if (images.isEmpty()) return emptyList()
        removeForgotten(site)
        for (image in images) image.isVisible = false
        val size = site.size
        val found = ArrayList<Pair<StoredImage, ImagePlacement>>()
        fun add(placement: Placement, row: Long, column: Int, cells: CellRect) {
            if (cells.fromRow >= cells.toRow || cells.fromColumn >= cells.toColumn) return
            val target = placement.target(size)
            val moved = target.copy(
                x = target.x + column * size.pixelsPerColumn,
                y = target.y + row.toInt() * size.pixelsPerRow,
            )
            // Nothing covers the text that the placeholders are in, except for the cursor.
            val z = if (placement.isVirtual) -1 else placement.z
            placement.image.isVisible = true
            found += placement.image to ImagePlacement(placement.image.image(colors), placement.source, moved, cells, z)
        }

        val corners = HashMap<Placement, CellPosition>()
        if (placements.any { it.isVirtual }) {
            for ((placement, row, column, cells) in findPlaceholders(lines, size)) {
                add(placement, row.toLong(), column, cells)
                val corner = corners[placement]
                corners[placement] = CellPosition(
                    minOf(cells.fromRow, corner?.row ?: Int.MAX_VALUE),
                    minOf(cells.fromColumn, corner?.column ?: Int.MAX_VALUE),
                )
            }
        }
        for (placement in placements) {
            if (placement.isVirtual) continue
            val (line, column) = position(placement) { corners[it]?.run { topLine + row to this.column } } ?: continue
            val row = line - topLine
            val extent = placement.extent(size)
            val from = (row + placement.hiddenAbove).coerceIn(0, size.rows.toLong()).toInt()
            val to = (row + extent.rows - placement.hiddenBelow).coerceIn(0, size.rows.toLong()).toInt()
            val start = column.coerceIn(0, size.columns)
            val end = (column.toLong() + extent.columns).coerceIn(0, size.columns.toLong()).toInt()
            add(placement, row, column, CellRect(from, to, start, end))
        }
        found.sortWith(compareBy({ it.second.z }, { it.first.id }))
        return found.map { it.second }
    }

    private data class Placeholder(val placement: Placement, val row: Int, val column: Int, var cells: CellRect)

    /** Where programs have written placeholders. Joins the rows of an image if they fit together. */
    private fun findPlaceholders(lines: List<TerminalLine>, size: TerminalSize): List<Placeholder> {
        val found = LinkedHashMap<List<Any>, Placeholder>()
        val all = ArrayList<Placeholder>()
        for ((row, line) in lines.withIndex()) {
            for (run in line.placeholders()) {
                val placement = placements.firstOrNull {
                    it.isVirtual && it.image.id == run.imageId && (run.placementId == 0L || it.id == run.placementId)
                } ?: continue
                val extent = placement.extent(size)
                // There may be more of them than the image has cells.
                val length = minOf(run.length, extent.columns - run.imageColumn)
                if (length <= 0 || run.imageRow >= extent.rows) continue
                val firstRow = row - run.imageRow
                val firstColumn = run.column - run.imageColumn
                val key = listOf(placement, firstRow, firstColumn, run.column, length)
                val above = found[key]
                if (above != null && above.cells.toRow == row) {
                    above.cells = above.cells.copy(toRow = row + 1)
                } else {
                    val cells = CellRect(row, row + 1, run.column, run.column + length)
                    all += Placeholder(placement, firstRow, firstColumn, cells).also { found[key] = it }
                }
            }
        }
        return all
    }

    /** The line and the column where it starts. [placeholders] tells that of a virtual one, if it is known. */
    private inline fun position(placement: Placement, placeholders: (Placement) -> Pair<Long, Int>?): Pair<Long, Int>? {
        var line = placement.line
        var column = placement.column.toLong()
        var ancestor = placement.parent
        while (ancestor != null) {
            if (ancestor.isVirtual) {
                val corner = placeholders(ancestor) ?: return null
                line += corner.first
                column += corner.second
                break
            }
            line += ancestor.line
            column += ancestor.column
            ancestor = ancestor.parent
        }
        return line to column.coerceIn(-MAX_TARGET.toLong(), MAX_TARGET.toLong()).toInt()
    }

    // Deleting

    private fun delete(command: GraphicsCommand, site: Site) {
        val what = command.char('d', 'a')
        val frees = what.isUpperCase()
        val id = command.long('p')
        fun covers(row: Long?, column: Long?, z: Int? = null) = { placement: Placement ->
            val position = if (placement.isVirtual || z != null && placement.z != z) null else position(placement) { null }
            position != null && run {
                val extent = placement.extent(site.size)
                val first = position.first - site.screenLine
                (row == null || row - 1 in first + placement.hiddenAbove until first + extent.rows - placement.hiddenBelow) &&
                    (column == null || column - 1 in position.second until position.second.toLong() + extent.columns)
            }
        }
        fun deleteImages(matching: List<StoredImage>) = delete(frees, matching.takeIf { id == 0L }.orEmpty()) {
            it.image in matching && (id == 0L || it.id == id)
        }
        val x = command.long('x')
        val y = command.long('y')
        when (what.lowercaseChar()) {
            'a' -> delete(frees, matches = isOnScreen(site))
            'i' -> deleteImages(images.filter { it.id != 0L && it.id == command.long('i') })
            'n' -> deleteImages(images.filter { it.number != 0L && it.number == command.long('I') }.takeLast(1))
            'r' -> deleteImages(images.filter { it.id != 0L && it.id in x..y })
            'c' -> delete(frees, matches = covers(site.row + 1L, site.column + 1L))
            'p' -> delete(frees, matches = covers(y, x))
            'q' -> delete(frees, matches = covers(y, x, command.long('z').toInt()))
            'x' -> delete(frees, matches = covers(null, x))
            'y' -> delete(frees, matches = covers(y, null))
            'z' -> delete(frees, matches = covers(null, null, command.long('z').toInt()))
            'f' -> deleteFrame(command, frees)
        }
    }

    private fun isOnScreen(site: Site) = { placement: Placement ->
        val line = if (placement.isVirtual) null else position(placement) { null }?.first
        line != null && line < site.screenLine + site.size.rows && line + placement.extent(site.size).rows > site.screenLine
    }

    /** Deletes the placements that match. With [frees] also the images of those, and [others], if nothing else shows them. */
    private inline fun delete(frees: Boolean, others: List<StoredImage> = emptyList(), matches: (Placement) -> Boolean) {
        val matching = placements.filterTo(HashSet(), matches)
        removePlacements(matching)
        if (frees) removeUnused(others + matching.map { it.image })
    }

    private fun deleteFrame(command: GraphicsCommand, frees: Boolean) {
        val image = findOrNull(command) ?: return
        if (image.frames.size <= 1) {
            if (frees) remove(listOf(image))
        } else {
            image.removeFrame(command.int('r').coerceIn(1, image.frames.size) - 1)
        }
    }

    private fun remove(removed: Collection<StoredImage>) {
        if (removed.isEmpty()) return
        val all = removed.toHashSet()
        images.removeAll(all)
        removePlacements(placements.filterTo(HashSet()) { it.image in all })
    }

    /** Also removes those that depend on them, and the images that nothing can show any more. */
    private fun removePlacements(removed: Set<Placement>) {
        if (removed.isEmpty()) return
        val all = HashSet(removed)
        do {
            val children = placements.filter { it.parent in all && it !in all }
            all += children
        } while (children.isNotEmpty())
        placements.removeAll(all)
        removeUnused(all.mapNotNull { placement -> placement.image.takeIf { it.id == 0L || placement !in removed } })
    }

    private fun removeUnused(candidates: Collection<StoredImage>) {
        if (candidates.isEmpty()) return
        val placed = placements.mapTo(HashSet()) { it.image }
        val unused = candidates.filterTo(HashSet()) { it !in placed }
        images.removeAll(unused)
    }

    /** Removes what has left the history. */
    private fun removeForgotten(site: Site) {
        val forgotten = placements.filterTo(HashSet()) {
            it.isAnchored && it.line < site.firstLine && it.line + it.extent(site.size).rows <= site.firstLine
        }
        removePlacements(forgotten)
    }

    /** The program has cleared the screen. */
    fun clearScreen(site: Site) {
        if (placements.isNotEmpty()) delete(frees = true, matches = isOnScreen(site))
    }

    fun clear() {
        images.clear()
        placements.clear()
        upload = null
    }

    // Moving with the text

    val isEmpty: Boolean get() = placements.isEmpty()
    val hasImages: Boolean get() = images.isNotEmpty()

    /**
     * The rows from [top] to [bottom] have moved by [count], which is negative for up. [before] and [after] are the
     * numbers of the first row of the screen.
     */
    fun scrolled(top: Int, bottom: Int, count: Int, before: Long, after: Long, size: TerminalSize) {
        val isWhole = top == 0 && bottom == size.rows - 1
        // The history has grown, so that everything keeps its number.
        if (isWhole && after - before == -count.toLong()) return
        val gone = HashSet<Placement>()
        for (placement in placements) {
            if (!placement.isAnchored) continue
            val rows = placement.extent(size).rows
            val first = placement.line - before + placement.hiddenAbove
            val last = placement.line - before + rows - placement.hiddenBelow - 1
            val isInHistory = if (isWhole && count > 0) last < 0 else first < 0
            val moves = if (isInHistory) top == 0 && count < 0 else isWhole || first >= top && last <= bottom
            placement.line += after - before + if (moves) count else 0
            if (!moves || isInHistory || isWhole) continue
            // The history takes what leaves the top of the screen.
            if (top > 0) placement.hiddenAbove += (top - first - count).coerceAtLeast(0).toInt()
            placement.hiddenBelow += (last + count - bottom).coerceAtLeast(0).toInt()
            if (placement.hiddenAbove + placement.hiddenBelow >= rows) gone += placement
        }
        removePlacements(gone)
    }

    /** Gives those that are in the text a new place. */
    fun moveAnchors(move: (line: Long, column: Int) -> Pair<Long, Int>) {
        for (placement in placements) {
            if (!placement.isAnchored) continue
            val (line, column) = move(placement.line, placement.column)
            placement.line = line
            placement.column = column
        }
    }

    // Animations

    private fun addFrame(command: GraphicsCommand, image: StoredImage, loaded: Loaded) {
        val pixels = (loaded.content as? FrameContent)?.pixels
        if (image.isIndexed || pixels == null) fail("EINVAL", "Images with indexed colours can't be animated")
        val x = command.int('x')
        val y = command.int('y')
        val overwrites = command.long('X') == 1L
        val gap = command.long('z').toInt()
        val edited = command.int('r').takeIf { it > 0 }?.let { image.frames.getOrNull(it - 1) }
        val previous = edited?.content
        if (edited != null) {
            val canvas = image.render(edited.content).copy()
            canvas.draw(pixels, x, y, overwrites)
            edited.content = FrameContent(canvas)
            if (gap != 0) edited.gap = gap.coerceAtLeast(0)
        } else {
            val base = command.int('c').takeIf { it > 0 }
                ?.let { image.frames.getOrNull(it - 1) ?: fail("EINVAL", "There is no such frame") }?.content
            // Those need a lot of work to show if they aren't shown in order.
            val shortBase = if (base != null && base.depth >= MAX_DEPTH) FrameContent(image.render(base)) else base
            val rgba = command.long('Y').toInt()
            val background = (rgba ushr 8) or (rgba shl 24)
            val content = FrameContent(pixels, x, y, shortBase, background, overwrites)
            image.frames += StoredImage.Frame(content, if (gap == 0) DEFAULT_GAP else gap.coerceAtLeast(0))
        }
        image.updateBytes()
        makeRoom(image)
        if (image.bytes > host.maxImageBytes) {
            if (edited != null) edited.content = previous!! else image.frames.removeLast()
            image.updateBytes()
            fail("ENOSPC", "Too many frames")
        }
    }

    private fun Pixels.copy() = Pixels(width, height, argb.copyOf())

    private fun compose(command: GraphicsCommand, image: StoredImage) {
        if (image.isIndexed) fail("EINVAL", "Images with indexed colours can't be composed")
        val source = image.frames.getOrNull(command.int('r') - 1) ?: fail("ENOENT", "There is no such source frame")
        val target = image.frames.getOrNull(command.int('c') - 1) ?: fail("ENOENT", "There is no such target frame")
        val width = command.long('w').takeIf { it > 0 } ?: image.width.toLong()
        val height = command.long('h').takeIf { it > 0 } ?: image.height.toLong()
        val fromX = command.long('X')
        val fromY = command.long('Y')
        val toX = command.long('x')
        val toY = command.long('y')
        if (maxOf(fromX, toX) + width > image.width || maxOf(fromY, toY) + height > image.height) {
            fail("EINVAL", "The rectangle is outside of the image")
        }
        if (source === target && fromX < toX + width && toX < fromX + width && fromY < toY + height && toY < fromY + height) {
            fail("EINVAL", "The rectangles overlap")
        }
        val canvas = image.render(target.content).copy()
        canvas.draw(
            image.render(source.content), toX.toInt(), toY.toInt(), overwrites = command.long('C') == 1L,
            fromX.toInt(), fromY.toInt(), width.toInt(), height.toInt(),
        )
        target.content = FrameContent(canvas)
        image.updateBytes()
        makeRoom(image)
    }

    private fun control(command: GraphicsCommand, image: StoredImage) {
        if (image.isIndexed) fail("EINVAL", "Images with indexed colours can't be animated")
        val gap = command.long('z').toInt()
        if (gap != 0) image.frames.getOrNull(command.int('r') - 1)?.gap = gap.coerceAtLeast(0)
        val current = command.int('c') - 1
        if (current in image.frames.indices) image.current = current
        when (command.long('s')) {
            1L -> StoredImage.Playback.Stopped
            2L -> StoredImage.Playback.WaitingForFrames
            3L -> StoredImage.Playback.Looping
            else -> null
        }?.let { image.setPlayback(it, host.timeSource.markNow()) }
        if (command.long('v') > 0) image.setMaxLoops(command.int('v') - 1)
    }

    /** Shows the next frame of animations whose time has come. Returns whether there was any. */
    fun animate(): Boolean {
        if (images.isEmpty()) return false
        var now: ComparableTimeMark? = null
        var hasChanged = false
        for (index in images.indices) {
            val image = images[index]
            if (!image.isPlaying) continue
            val mark = now ?: host.timeSource.markNow().also { now = it }
            if (image.remaining(mark) <= 0 && image.advance(mark)) hasChanged = true
        }
        return hasChanged
    }

    /** The time until [animate] has something to do, or null if nothing moves. */
    fun untilNextFrame(): Duration? {
        if (images.isEmpty()) return null
        var now: ComparableTimeMark? = null
        var minRemaining = Long.MAX_VALUE
        for (index in images.indices) {
            val image = images[index]
            if (!image.isPlaying) continue
            val mark = now ?: host.timeSource.markNow().also { now = it }
            val remaining = image.remaining(mark)
            if (remaining < minRemaining) minRemaining = remaining
        }
        return if (minRemaining == Long.MAX_VALUE) null else minRemaining.coerceAtLeast(1).milliseconds
    }

    private companion object {
        const val OK = "OK"
        const val MAX_SIDE = 10_000
        const val MAX_PIXELS = 100_000_000L

        /** An array can't have more, and some space is needed for growing. */
        const val MAX_DATA = 400_000_000L
        const val MAX_CELLS = 10_000
        const val MAX_TARGET = 1_000_000
        const val MAX_PLACEMENTS = 10_000
        const val MAX_ANCESTORS = 16
        const val MAX_DEPTH = 64

        /** In milliseconds. */
        const val DEFAULT_GAP = 40

        /** Programs tend to count from 1. These still fit the colour of a placeholder. */
        const val FIRST_OWN_ID = 0x800000L
        val FORMATS = listOf(8L, 16L, 24L, 32L, 100L)
        val BASE64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

        /** Only the first part of an image has these. */
        const val CONTENT_KEYS = "fstvo"

        const val TRANSMISSION_KEYS = "tofsvSON"
        const val PLACEMENT_KEYS = "pxywhXYcrCUzPQHV"
        val SUPPORTED_KEYS = mapOf(
            't' to TRANSMISSION_KEYS,
            'q' to TRANSMISSION_KEYS,
            'T' to TRANSMISSION_KEYS + PLACEMENT_KEYS,
            'p' to PLACEMENT_KEYS,
            'f' to TRANSMISSION_KEYS + "xycrzXY",
            'a' to "svrcz",
            'c' to "rcxywhXYC",
            'd' to "dpxyz",
        )
    }
}
