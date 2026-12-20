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
        fun inflateZlib(data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int): ByteArray =
            inflate(data, limit, expected, length, offset)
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
    private class Upload(val command: GraphicsCommand, initialCapacity: Int = 0) {
        var data = if (initialCapacity > 0) ByteArray(initialCapacity) else EMPTY_BYTES
        var size = 0
        var quiet = command.long('q')
        var error: GraphicsException? = null
    }

    private class GraphicsException(val code: String, message: String) : Exception(message)

    private val images = ArrayList<StoredImage>()
    private val imagesById = HashMap<Long, StoredImage>()
    private val placements = ArrayList<Placement>()
    private val scratchCommand = GraphicsCommand()
    private val zlibInflater: ZlibInflater = { data, offset, length, limit, expected ->
        host.inflateZlib(data, offset, length, limit, expected)
    }
    private var upload: Upload? = null
    private var nextId = FIRST_OWN_ID

    /** True while receiving a multi-chunk image transfer. */
    val isUploading: Boolean get() = upload != null

    /** Does what the [command] says. Returns how far that moves the cursor, or null if it stays. */
    fun execute(bytes: ByteArray, start: Int, end: Int, site: Site): Extent? {
        val command = scratchCommand
        if (!command.parseInto(bytes, start, end)) return null
        val action = command.char('a', 't')
        if (action == 'q' && command.has('e')) {
            if (command.long('i') != 0L && command.long('q') == 0L) send(command, command.long('i'), supportedKeys(command))
            return null
        }
        // Skip scanning placements on intermediate chunks of a multi-part upload.
        if (action == 't' || action == 'T' || action == 'q' || action == 'f') {
            return receive(command, bytes, end, site)
        }
        if (placements.isNotEmpty()) removeForgotten(site)
        when (action) {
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
        val continues = unfinished != null && !command.hasAny(GraphicsCommand.CONTENT_MASK) &&
            (!command.has('a') || command.char('a', 't') == unfinished.command.char('a', 't'))
        // Per the kitty protocol, chunking (`m=1`) only applies to direct transmission (`t=d`).
        val isMore = command.long('m') == 1L && (continues || command.char('t', 'd') == 'd')
        val current = if (continues) {
            unfinished
        } else {
            val saved = if (isMore) command.copy() else command
            Upload(saved, initialUploadCapacity(saved, isMore, end - command.dataStart))
        }
        if (command.has('q')) current.quiet = command.long('q')
        append(current, bytes, command.dataStart, end)
        if (isMore) {
            this.upload = current
            return null
        }
        this.upload = null
        if (placements.isNotEmpty()) removeForgotten(site)
        return finish(current, site)
    }

    /** Sizes the buffer up front when the protocol already tells us the raw image size, avoiding repeated doublings. */
    private fun initialUploadCapacity(command: GraphicsCommand, isMore: Boolean, encodedLength: Int): Int {
        val limit = minOf(host.maxImageBytes, MAX_DATA)
        if (isMore && command.char('t', 'd') == 'd' && !command.has('o')) {
            val format = if (command.has('f')) command.long('f') else 32L
            if (format == 8L || format == 16L || format == 24L || format == 32L) {
                val width = command.int('s')
                val height = command.int('v')
                if (width in 1..MAX_SIDE && height in 1..MAX_SIDE) {
                    val expected = width.toLong() * height * (format / 8)
                    if (expected in 1..limit) {
                        // Extra 3 bytes cover Base64's upper bound on the final chunk without growing.
                        return minOf(expected + 3, limit).toInt()
                    }
                }
            }
            return minOf(maxOf(encodedLength / 4 * 3 + 3L, 64L * 1024), limit).toInt()
        }
        return 0
    }

    private fun append(upload: Upload, bytes: ByteArray, start: Int, end: Int) {
        if (upload.error != null) return
        val encoded = end - start
        if (encoded <= 0) return
        val maxData = minOf(host.maxImageBytes, MAX_DATA)
        val needed = upload.size.toLong() + (encoded / 4) * 3 + 3
        if (needed > maxData) {
            upload.error = GraphicsException("EFBIG", "Too much data")
            upload.data = EMPTY_BYTES
            return
        }
        val neededInt = needed.toInt()
        // Most images come in many parts.
        if (neededInt > upload.data.size) {
            val nextSize = if (upload.size == 0) neededInt else minOf(maxData, maxOf(needed, upload.data.size.toLong() * 2)).toInt()
            upload.data = upload.data.copyOf(nextSize)
        }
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
                    if (id != 0L) imagesById[id]?.let { remove(listOf(it)) }
                    if (id != 0L || action == 'T') {
                        val image = StoredImage(id, number, loaded.width, loaded.height, loaded.content)
                        images += image
                        if (id != 0L) imagesById[id] = image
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
        while (nextId in imagesById) nextId++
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

        var data = upload.data
        var dataLength = upload.size
        if (location != null) {
            val length = command.int('S')
            val maxLength = if (length > 0) minOf(length.toLong(), MAX_DATA).toInt() else if (isCompressed) MAX_DATA.toInt() else size
            val name = data.decodeToString(0, dataLength)
            data = host.readImage(location, name, command.long('O'), maxLength) ?: failToRead()
            dataLength = data.size
            if (dataLength < length) failToRead()
        }
        if (isCompressed) {
            data = host.inflateZlib(data, 0, dataLength, size, if (isPng) command.int('S') else size)
            dataLength = data.size
        }
        if (isPng) {
            val pixels = decodePng(data, MAX_SIDE, maxPixels, dataLength, zlibInflater)
            return Loaded(pixels.width, pixels.height, FrameContent(pixels))
        }
        if (dataLength < size) if (location != null) failToRead() else fail("ENODATA", "Expected $size bytes, got $dataLength")
        return Loaded(width, height, content(data, dataLength, width, height, bytesPerPixel))
    }

    private fun content(data: ByteArray, dataLength: Int, width: Int, height: Int, bytesPerPixel: Int): ImageContent {
        if (bytesPerPixel <= 2) {
            val exact = if (data.size == dataLength) data else data.copyOf(dataLength)
            return IndexedContent(exact, hasAlpha = bytesPerPixel == 2)
        }
        val expectedBytes = width * height * 4
        if (bytesPerPixel == 4) {
            // Reuse the decoded array directly if it has no huge wasted slack.
            val rgba = if (data.size <= expectedBytes + 64) data else data.copyOf(expectedBytes)
            return FrameContent(Pixels(width, height, rgba, isOpaque = false))
        }
        val rgba = ByteArray(expectedBytes)
        var src = 0
        var dst = 0
        while (dst < expectedBytes) {
            rgba[dst] = data[src]
            rgba[dst + 1] = data[src + 1]
            rgba[dst + 2] = data[src + 2]
            rgba[dst + 3] = -1
            src += 3
            dst += 4
        }
        return FrameContent(Pixels(width, height, rgba, isOpaque = true))
    }

    private fun find(command: GraphicsCommand): StoredImage = findOrNull(command) ?: fail("ENOENT", "There is no such image")

    private fun findOrNull(command: GraphicsCommand): StoredImage? {
        val id = command.long('i')
        if (id != 0L) return imagesById[id]
        val number = command.long('I')
        if (number == 0L) return null
        // Of several with the same number, the newest counts.
        for (i in images.lastIndex downTo 0) {
            val image = images[i]
            if (image.number == number) return image
        }
        return null
    }

    /** Forgets the oldest images if there isn't enough memory, and first those that aren't shown. */
    private fun makeRoom(newest: StoredImage) {
        var bytes = 0L
        for (i in images.indices) bytes += images[i].bytes
        if (bytes <= host.maxImageBytes) return
        val placed = HashSet<StoredImage>(placements.size * 2 + 1)
        for (i in placements.indices) placed += placements[i].image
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
        var oldIndex = -1
        if (id != 0L) {
            for (i in placements.indices) {
                val p = placements[i]
                if (p.image === image && p.id == id) {
                    oldIndex = i
                    break
                }
            }
        }
        val old = if (oldIndex >= 0) placements[oldIndex] else null
        val parent = if (command.long('P') != 0L) findParent(command) else null
        if (parent != null) {
            if (isVirtual) fail("EINVAL", "A virtual placement can't have a parent")
            var depth = 0
            var ancestor: Placement? = parent
            while (ancestor != null) {
                if (old != null && ancestor === old) fail("ECYCLE", "The placement would be its own ancestor")
                depth++
                if (depth >= MAX_ANCESTORS) fail("ETOODEEP", "Too many ancestors")
                ancestor = ancestor.parent
            }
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
            for (i in placements.indices) {
                val child = placements[i]
                if (child.parent === old) child.parent = placement
            }
            placements[oldIndex] = placement
        } else {
            // An anonymous opaque placement covering an identical earlier one makes the older frame unreachable.
            val coveredIndex = if (placement.image.id == 0L && placement.isAnchored && placement.image.isOpaque) {
                findCoveredAnonymous(placement)
            } else {
                -1
            }
            if (coveredIndex >= 0) {
                val replaced = placements[coveredIndex]
                placements[coveredIndex] = placement
                removeUnused(listOf(replaced.image))
            } else {
                placements += placement
                if (placements.size > MAX_PLACEMENTS) removePlacements(setOf(placements.first()))
            }
        }
        return placement.extent(site.size).takeIf { placement.isAnchored && command.long('C') != 1L }
    }

    private fun findCoveredAnonymous(placement: Placement): Int {
        for (i in placements.lastIndex downTo 0) {
            val other = placements[i]
            if (other.image.id != 0L || !other.isAnchored) continue
            if (other.line != placement.line || other.column != placement.column) continue
            if (other.offsetX != placement.offsetX || other.offsetY != placement.offsetY) continue
            if (other.columns != placement.columns || other.rows != placement.rows) continue
            if (other.source.width != placement.source.width || other.source.height != placement.source.height) continue
            if (other.z != placement.z || other.hiddenAbove != 0 || other.hiddenBelow != 0) continue
            var hasChild = false
            for (j in placements.indices) {
                if (placements[j].parent === other) {
                    hasChild = true
                    break
                }
            }
            if (!hasChild) return i
        }
        return -1
    }

    private fun findParent(command: GraphicsCommand): Placement {
        val image = command.long('P')
        val id = command.long('Q')
        for (i in placements.indices) {
            val p = placements[i]
            if (p.image.id == image && (id == 0L || p.id == id)) return p
        }
        fail("ENOPARENT", "There is no such parent")
    }

    /** What is in view, from the lowest to the highest. */
    fun visible(topLine: Long, site: Site, lines: List<TerminalLine>, colors: ImageColors): List<ImagePlacement> {
        if (images.isEmpty()) return emptyList()
        if (placements.isNotEmpty()) removeForgotten(site)
        if (placements.isEmpty()) {
            for (i in images.indices) {
                val img = images[i]
                img.isVisible = false
                img.clearCompositeCache()
            }
            return emptyList()
        }
        for (i in images.indices) images[i].isVisible = false
        val size = site.size
        val found = ArrayList<Pair<StoredImage, ImagePlacement>>(placements.size)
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

        var hasVirtual = false
        for (i in placements.indices) {
            if (placements[i].isVirtual) {
                hasVirtual = true
                break
            }
        }
        val corners = if (hasVirtual) {
            val map = HashMap<Placement, CellPosition>()
            for (placeholder in findPlaceholders(lines, size)) {
                add(placeholder.placement, placeholder.row.toLong(), placeholder.column, placeholder.cells)
                val corner = map[placeholder.placement]
                map[placeholder.placement] = CellPosition(
                    minOf(placeholder.cells.fromRow, corner?.row ?: Int.MAX_VALUE),
                    minOf(placeholder.cells.fromColumn, corner?.column ?: Int.MAX_VALUE),
                )
            }
            map
        } else {
            null
        }
        for (i in placements.indices) {
            val placement = placements[i]
            if (placement.isVirtual) continue
            val (line, column) = position(placement) { corners?.get(it)?.run { topLine + row to this.column } } ?: continue
            val row = line - topLine
            val extent = placement.extent(size)
            val from = (row + placement.hiddenAbove).coerceIn(0, size.rows.toLong()).toInt()
            val to = (row + extent.rows - placement.hiddenBelow).coerceIn(0, size.rows.toLong()).toInt()
            val start = column.coerceIn(0, size.columns)
            val end = (column.toLong() + extent.columns).coerceIn(0, size.columns.toLong()).toInt()
            add(placement, row, column, CellRect(from, to, start, end))
        }
        for (i in images.indices) {
            val img = images[i]
            if (!img.isVisible) img.clearCompositeCache()
        }
        if (found.size <= 1) return if (found.isEmpty()) emptyList() else listOf(found[0].second)
        found.sortWith(PLACEMENT_ORDER)
        return cullOccluded(found, size)
    }

    /** Drops placements completely hidden behind a later opaque placement in the same layer. */
    private fun cullOccluded(found: List<Pair<StoredImage, ImagePlacement>>, size: TerminalSize): List<ImagePlacement> {
        val count = found.size
        val cellW = size.pixelsPerColumn
        val cellH = size.pixelsPerRow
        val left = IntArray(count)
        val top = IntArray(count)
        val right = IntArray(count)
        val bottom = IntArray(count)
        for (i in 0 until count) {
            val p = found[i].second
            val t = p.target
            val c = p.cells
            left[i] = maxOf(t.x, c.fromColumn * cellW)
            top[i] = maxOf(t.y, c.fromRow * cellH)
            right[i] = minOf(t.x + t.width, c.toColumn * cellW)
            bottom[i] = minOf(t.y + t.height, c.toRow * cellH)
        }
        val keep = BooleanArray(count) { true }
        var kept = count
        for (i in 0 until count - 1) {
            if (left[i] >= right[i] || top[i] >= bottom[i]) {
                keep[i] = false
                kept--
                continue
            }
            val layer = found[i].second.layer
            for (j in count - 1 downTo i + 1) {
                if (!found[j].first.isOpaque) continue
                if (found[j].second.layer != layer) continue
                if (left[j] <= left[i] && top[j] <= top[i] && right[j] >= right[i] && bottom[j] >= bottom[i]) {
                    keep[i] = false
                    kept--
                    break
                }
            }
        }
        val result = ArrayList<ImagePlacement>(kept)
        for (i in 0 until count) if (keep[i]) result += found[i].second
        return result
    }

    private data class PlaceholderKey(val placement: Placement, val firstRow: Int, val firstColumn: Int, val column: Int, val length: Int)
    private data class Placeholder(val placement: Placement, val row: Int, val column: Int, var cells: CellRect)

    /** Where programs have written placeholders. Joins the rows of an image if they fit together. */
    private fun findPlaceholders(lines: List<TerminalLine>, size: TerminalSize): List<Placeholder> {
        val byImage = HashMap<Long, ArrayList<Placement>>()
        for (i in placements.indices) {
            val p = placements[i]
            if (p.isVirtual) byImage.getOrPut(p.image.id) { ArrayList(2) } += p
        }
        val found = HashMap<PlaceholderKey, Placeholder>()
        val all = ArrayList<Placeholder>()
        for (row in lines.indices) {
            val runs = lines[row].placeholders()
            for (r in runs.indices) {
                val run = runs[r]
                val candidates = byImage[run.imageId] ?: continue
                var placement: Placement? = null
                for (c in candidates.indices) {
                    val p = candidates[c]
                    if (run.placementId == 0L || p.id == run.placementId) {
                        placement = p
                        break
                    }
                }
                if (placement == null) continue
                val extent = placement.extent(size)
                // There may be more of them than the image has cells.
                val length = minOf(run.length, extent.columns - run.imageColumn)
                if (length <= 0 || run.imageRow >= extent.rows) continue
                val firstRow = row - run.imageRow
                val firstColumn = run.column - run.imageColumn
                val key = PlaceholderKey(placement, firstRow, firstColumn, run.column, length)
                val above = found[key]
                if (above != null && above.cells.toRow == row) {
                    above.cells = above.cells.copy(toRow = row + 1)
                } else {
                    val cells = CellRect(row, row + 1, run.column, run.column + length)
                    val p = Placeholder(placement, firstRow, firstColumn, cells)
                    found[key] = p
                    all += p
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
            'i' -> deleteImages(listOfNotNull(command.long('i').takeIf { it != 0L }?.let(imagesById::get)))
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
        for (image in all) if (image.id != 0L && imagesById[image.id] === image) imagesById.remove(image.id)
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
        val placed = HashSet<StoredImage>(placements.size * 2 + 1)
        for (i in placements.indices) placed += placements[i].image
        val unused = candidates.filterTo(HashSet()) { it !in placed }
        if (unused.isEmpty()) return
        images.removeAll(unused)
        for (image in unused) if (image.id != 0L && imagesById[image.id] === image) imagesById.remove(image.id)
    }

    /** Removes what has left the history. */
    private fun removeForgotten(site: Site) {
        var forgotten: HashSet<Placement>? = null
        val firstLine = site.firstLine
        val size = site.size
        for (i in placements.indices) {
            val p = placements[i]
            if (p.isAnchored && p.line < firstLine && p.line + p.extent(size).rows <= firstLine) {
                if (forgotten == null) forgotten = HashSet()
                forgotten += p
            }
        }
        if (forgotten != null) removePlacements(forgotten)
    }

    /** The program has cleared the screen. */
    fun clearScreen(site: Site) {
        if (placements.isNotEmpty()) delete(frees = true, matches = isOnScreen(site))
    }

    fun clear() {
        images.clear()
        imagesById.clear()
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
        var gone: HashSet<Placement>? = null
        for (i in placements.indices) {
            val placement = placements[i]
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
            if (placement.hiddenAbove + placement.hiddenBelow >= rows) {
                if (gone == null) gone = HashSet()
                gone += placement
            }
        }
        if (gone != null) removePlacements(gone)
    }

    /** Gives those that are in the text a new place. */
    fun moveAnchors(move: (line: Long, column: Int) -> Pair<Long, Int>) {
        for (i in placements.indices) {
            val placement = placements[i]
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
            val background = command.long('Y').toInt()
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

    private fun Pixels.copy() = Pixels(width, height, rgba.copyOf(width * height * 4))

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
        val EMPTY_BYTES = ByteArray(0)
        val FORMATS = listOf(8L, 16L, 24L, 32L, 100L)
        val BASE64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
        val PLACEMENT_ORDER = compareBy<Pair<StoredImage, ImagePlacement>>({ it.second.z }, { it.first.id })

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
