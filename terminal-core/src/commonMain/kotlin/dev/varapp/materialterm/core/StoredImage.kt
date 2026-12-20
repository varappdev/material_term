package dev.varapp.materialterm.core

import kotlin.time.ComparableTimeMark

/** An image that the program has sent, with everything that it has added for an animation. */
internal class StoredImage(
    /** 0 if the program didn't give it one, and can't use it again. */
    val id: Long,
    val number: Long,
    val width: Int,
    val height: Int,
    private val content: ImageContent,
) {
    enum class Playback { Stopped, WaitingForFrames, Looping }

    class Frame(content: FrameContent, var gap: Int) {
        var content: FrameContent = content
            set(value) {
                field = value
                cached = null
                cachedOwnsPixels = false
            }

        /** Rendered snapshot for identity caching across looping animation frames. */
        var cached: TerminalImage? = null
        var cachedOwnsPixels: Boolean = false
    }

    val frames = ArrayList<Frame>()
    var current = 0
    var playback = Playback.Stopped
        private set
    private var loops = 0

    /** 0 if there is no limit. */
    private var maxLoops = 0
    private var shownAt: ComparableTimeMark? = null

    /** It was in the last frame of the terminal. Others don't have to move. */
    var isVisible = false

    private var shown: TerminalImage? = null
    private var shownContent: Any? = null
    private var compositeCacheBytes = 0L

    val isIndexed get() = content is IndexedContent

    val isOpaque: Boolean
        get() = when (content) {
            is IndexedContent -> !content.hasAlpha
            is FrameContent -> frames.size == 1 && frames[0].content.let {
                it.base == null && it.pixels.isOpaque && it.x == 0 && it.y == 0 &&
                    it.pixels.width == width && it.pixels.height == height
            }
        }

    /** How much memory it takes. */
    var bytes = 0L
        private set

    init {
        if (content is FrameContent) frames += Frame(content, gap = 0)
        updateBytes()
    }

    fun updateBytes() {
        // Frames share what they are based on.
        val counted = HashSet<FrameContent>()
        var total = if (content is IndexedContent) width.toLong() * height * 4 else 0L
        for (i in frames.indices) {
            var content: FrameContent? = frames[i].content
            while (content != null && counted.add(content)) {
                total += content.pixels.width.toLong() * content.pixels.height * 4
                content = content.base
            }
        }
        bytes = total
    }

    /** Clears rendered composite caches once the image leaves view. */
    fun clearCompositeCache() {
        if (compositeCacheBytes == 0L) return
        for (i in frames.indices) {
            val frame = frames[i]
            if (frame.cachedOwnsPixels) {
                frame.cached = null
                frame.cachedOwnsPixels = false
            }
        }
        compositeCacheBytes = 0L
    }

    /** What it looks like now. */
    fun image(colors: ImageColors): TerminalImage {
        if (this.content is IndexedContent) {
            shown?.let { if (shownContent == colors) return it }
            return TerminalImage(this.content.render(width, height, colors)).also {
                shown = it
                shownContent = colors
            }
        }
        val frame = frames[current]
        frame.cached?.let {
            shown = it
            shownContent = frame.content
            return it
        }
        shown?.let { if (shownContent === frame.content) return it }
        val rendered = render(frame.content)
        val image = TerminalImage(rendered)
        shown = image
        shownContent = frame.content
        val isShared = rendered.rgba === frame.content.pixels.rgba
        if (isShared) {
            frame.cached = image
            frame.cachedOwnsPixels = false
        } else if (frames.size > 1 && compositeCacheBytes + rendered.rgba.size <= MAX_COMPOSITE_CACHE) {
            frame.cached = image
            frame.cachedOwnsPixels = true
            compositeCacheBytes += rendered.rgba.size
        }
        return image
    }

    /** All pixels of a frame. */
    fun render(content: FrameContent): Pixels {
        val steps = ArrayList<FrameContent>()
        var step: FrameContent? = content
        // The frame that is shown now is often the base of the next one.
        while (step != null && step !== shownContent) {
            steps += step
            step = step.base
        }
        val base = if (step != null) shown!!.rgba else null
        if (steps.isEmpty()) return Pixels(width, height, base!!)
        if (base == null && steps.size == 1 && content.isWhole(width, height)) return content.pixels
        val byteCount = width * height * 4
        val rgba = if (base != null) {
            base.copyOf(byteCount)
        } else {
            ByteArray(byteCount).also { fillRgba(it, steps.last().background) }
        }
        val canvas = Pixels(width, height, rgba)
        for (index in steps.indices.reversed()) steps[index].run { canvas.draw(pixels, x, y, overwrites) }
        return canvas
    }

    fun setPlayback(playback: Playback, now: ComparableTimeMark) {
        if (this.playback == Playback.Stopped) shownAt = now
        this.playback = playback
        loops = 0
    }

    fun setMaxLoops(loops: Int) {
        maxLoops = loops
    }

    val isPlaying: Boolean
        get() = isVisible && playback != Playback.Stopped && (maxLoops == 0 || loops < maxLoops) && frames.size > 1 &&
            hasPositiveGap() && (playback == Playback.Looping || current < frames.lastIndex)

    private fun hasPositiveGap(): Boolean {
        for (i in frames.indices) if (frames[i].gap > 0) return true
        return false
    }

    /** The time until the next frame. */
    fun remaining(now: ComparableTimeMark): Long = frames[current].gap - (now - (shownAt ?: now)).inWholeMilliseconds

    /** Goes on to the next frame that has a duration. Returns false if it stays where it is. */
    fun advance(now: ComparableTimeMark): Boolean {
        var next = current
        do {
            next++
            if (next == frames.size) {
                if (playback == Playback.WaitingForFrames) return false
                loops++
                if (maxLoops != 0 && loops >= maxLoops) return false
                next = 0
            }
        } while (frames[next].gap <= 0)
        shownAt = now
        val isOther = next != current
        current = next
        return isOther
    }

    fun removeFrame(index: Int) {
        val removed = frames.removeAt(index)
        if (removed.cachedOwnsPixels) {
            compositeCacheBytes = (compositeCacheBytes - (removed.cached?.rgba?.size ?: 0)).coerceAtLeast(0L)
        }
        if (current > index || current == frames.size) current--
        updateBytes()
    }

    private companion object {
        const val MAX_COMPOSITE_CACHE = 32L * 1024 * 1024
    }
}

private fun fillRgba(rgba: ByteArray, color: Int) {
    if (color == 0) return
    val r = (color ushr 24).toByte()
    val g = (color ushr 16).toByte()
    val b = (color ushr 8).toByte()
    val a = color.toByte()
    var i = 0
    while (i < rgba.size) {
        rgba[i] = r
        rgba[i + 1] = g
        rgba[i + 2] = b
        rgba[i + 3] = a
        i += 4
    }
}

/** The colours that an image may take from the terminal. */
internal data class ImageColors(val palette: TerminalPalette, val isReversed: Boolean) {
    /** 0x00RRGGBB by the index in the image. */
    fun table(): IntArray {
        val foreground = if (isReversed) palette.background else palette.foreground
        val background = if (isReversed) palette.foreground else palette.background
        val special = intArrayOf(
            background, foreground, palette.selection, foreground, palette.cursor, background, foreground, foreground,
        )
        return IntArray(256) { if (it < FIRST_SPECIAL) palette.indexed[it] else special[it - FIRST_SPECIAL] }
    }

    private companion object {
        const val FIRST_SPECIAL = 248
    }
}

internal sealed interface ImageContent

/** Indexes of colours, each with an alpha after it if [hasAlpha]. */
internal class IndexedContent(private val data: ByteArray, val hasAlpha: Boolean) : ImageContent {
    fun render(width: Int, height: Int, colors: ImageColors): Pixels {
        val table = colors.table()
        val count = width * height
        val rgba = ByteArray(count * 4)
        var dst = 0
        if (hasAlpha) {
            var src = 0
            while (dst < rgba.size) {
                val rgb = table[data[src].toInt() and 0xFF]
                rgba[dst] = (rgb ushr 16).toByte()
                rgba[dst + 1] = (rgb ushr 8).toByte()
                rgba[dst + 2] = rgb.toByte()
                rgba[dst + 3] = data[src + 1]
                src += 2
                dst += 4
            }
        } else {
            var src = 0
            while (dst < rgba.size) {
                val rgb = table[data[src++].toInt() and 0xFF]
                rgba[dst] = (rgb ushr 16).toByte()
                rgba[dst + 1] = (rgb ushr 8).toByte()
                rgba[dst + 2] = rgb.toByte()
                rgba[dst + 3] = -1
                dst += 4
            }
        }
        return Pixels(width, height, rgba)
    }
}

/**
 * [pixels] on top of another frame, or of a plain colour. This never changes, so that frames which are based on
 * another one stay the same when that one is edited.
 */
internal class FrameContent(
    val pixels: Pixels,
    val x: Int = 0,
    val y: Int = 0,
    val base: FrameContent? = null,
    /** Packed as 0xRRGGBBAA. */
    val background: Int = 0,
    val overwrites: Boolean = false,
) : ImageContent {
    val depth: Int = if (base == null) 0 else base.depth + 1

    fun isWhole(width: Int, height: Int) =
        x == 0 && y == 0 && pixels.width == width && pixels.height == height && (overwrites || background == 0)
}

/** Draws the part of [source] that has its corner at [sourceX] and [sourceY], as far as both reach. */
internal fun Pixels.draw(
    source: Pixels,
    x: Int,
    y: Int,
    overwrites: Boolean,
    sourceX: Int = 0,
    sourceY: Int = 0,
    width: Int = source.width,
    height: Int = source.height,
) {
    val columns = minOf(width, this.width - x)
    if (columns <= 0) return
    val srcBytes = source.rgba
    val dstBytes = rgba
    val rowCount = minOf(height, this.height - y)
    val spanBytes = columns * 4
    if (overwrites) {
        for (row in 0 until rowCount) {
            val from = ((sourceY + row) * source.width + sourceX) * 4
            val to = ((y + row) * this.width + x) * 4
            srcBytes.copyInto(dstBytes, to, from, from + spanBytes)
        }
    } else {
        for (row in 0 until rowCount) {
            var from = ((sourceY + row) * source.width + sourceX) * 4
            var to = ((y + row) * this.width + x) * 4
            val toEnd = to + spanBytes
            while (to < toEnd) {
                val alpha = srcBytes[from + 3].toInt() and 0xFF
                if (alpha == 0xFF) {
                    dstBytes[to] = srcBytes[from]
                    dstBytes[to + 1] = srcBytes[from + 1]
                    dstBytes[to + 2] = srcBytes[from + 2]
                    dstBytes[to + 3] = -1
                } else if (alpha != 0) {
                    val underAlpha = dstBytes[to + 3].toInt() and 0xFF
                    if (underAlpha == 0) {
                        dstBytes[to] = srcBytes[from]
                        dstBytes[to + 1] = srcBytes[from + 1]
                        dstBytes[to + 2] = srcBytes[from + 2]
                        dstBytes[to + 3] = srcBytes[from + 3]
                    } else {
                        val overWeight = alpha * 0xFF
                        val underWeight = underAlpha * (0xFF - alpha)
                        val total = overWeight + underWeight
                        val half = total ushr 1
                        val r = ((srcBytes[from].toInt() and 0xFF) * overWeight + (dstBytes[to].toInt() and 0xFF) * underWeight + half) / total
                        val g = ((srcBytes[from + 1].toInt() and 0xFF) * overWeight + (dstBytes[to + 1].toInt() and 0xFF) * underWeight + half) / total
                        val b = ((srcBytes[from + 2].toInt() and 0xFF) * overWeight + (dstBytes[to + 2].toInt() and 0xFF) * underWeight + half) / total
                        dstBytes[to] = r.toByte()
                        dstBytes[to + 1] = g.toByte()
                        dstBytes[to + 2] = b.toByte()
                        dstBytes[to + 3] = ((total + 127) / 0xFF).toByte()
                    }
                }
                from += 4
                to += 4
            }
        }
    }
}
