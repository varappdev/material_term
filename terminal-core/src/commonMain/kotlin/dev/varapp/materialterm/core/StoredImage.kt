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

    class Frame(var content: FrameContent, var gap: Int)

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

    val isIndexed get() = content is IndexedContent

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
        var pixels = if (content is IndexedContent) width.toLong() * height else 0L
        for (frame in frames) {
            var content: FrameContent? = frame.content
            while (content != null && counted.add(content)) {
                pixels += content.pixels.argb.size
                content = content.base
            }
        }
        bytes = pixels * 4
    }

    /** What it looks like now. */
    fun image(colors: ImageColors): TerminalImage {
        val content = if (content is IndexedContent) colors else frames[current].content
        shown?.let { if (shownContent == content) return it }
        val image = when (this.content) {
            is IndexedContent -> this.content.render(width, height, colors)
            is FrameContent -> render(frames[current].content)
        }
        return TerminalImage(image).also {
            shown = it
            shownContent = content
        }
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
        val base = if (step != null) shown!!.argb else null
        if (steps.isEmpty()) return Pixels(width, height, base!!)
        if (base == null && steps.size == 1 && content.isWhole(width, height)) return content.pixels
        val canvas = Pixels(width, height, base?.copyOf() ?: IntArray(width * height).apply { fill(steps.last().background) })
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
            frames.any { it.gap > 0 } && (playback == Playback.Looping || current < frames.lastIndex)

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
        frames.removeAt(index)
        if (current > index || current == frames.size) current--
        updateBytes()
    }
}

/** The colours that an image may take from the terminal. */
internal data class ImageColors(val palette: TerminalPalette, val isReversed: Boolean) {
    /** 0xAARRGGBB by the index in the image. */
    fun table(): IntArray {
        val foreground = if (isReversed) palette.background else palette.foreground
        val background = if (isReversed) palette.foreground else palette.background
        val special = intArrayOf(
            background, foreground, palette.selection, foreground, palette.cursor, background, foreground, foreground,
        )
        return IntArray(256) { (0xFF shl 24) or if (it < FIRST_SPECIAL) palette.indexed[it] else special[it - FIRST_SPECIAL] }
    }

    private companion object {
        const val FIRST_SPECIAL = 248
    }
}

internal sealed interface ImageContent

/** Indexes of colours, each with an alpha after it if [hasAlpha]. */
internal class IndexedContent(private val data: ByteArray, private val hasAlpha: Boolean) : ImageContent {
    fun render(width: Int, height: Int, colors: ImageColors): Pixels {
        val table = colors.table()
        val argb = IntArray(width * height) {
            if (hasAlpha) {
                (table[data[it * 2].toInt() and 0xFF] and 0xFFFFFF) or (data[it * 2 + 1].toInt() shl 24)
            } else {
                table[data[it].toInt() and 0xFF]
            }
        }
        return Pixels(width, height, argb)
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
    for (row in 0 until minOf(height, this.height - y)) {
        val from = (sourceY + row) * source.width + sourceX
        val to = (y + row) * this.width + x
        if (overwrites) {
            source.argb.copyInto(argb, to, from, from + columns)
        } else {
            for (column in 0 until columns) argb[to + column] = blend(argb[to + column], source.argb[from + column])
        }
    }
}

private fun blend(under: Int, over: Int): Int {
    val alpha = over ushr 24
    val underAlpha = under ushr 24
    if (alpha == 0xFF || underAlpha == 0) return over
    if (alpha == 0) return under
    val overWeight = alpha * 0xFF
    val underWeight = underAlpha * (0xFF - alpha)
    val total = overWeight + underWeight
    fun channel(shift: Int) =
        ((((over ushr shift) and 0xFF) * overWeight + ((under ushr shift) and 0xFF) * underWeight + total / 2) / total) shl shift
    return (((total + 127) / 0xFF) shl 24) or channel(16) or channel(8) or channel(0)
}
