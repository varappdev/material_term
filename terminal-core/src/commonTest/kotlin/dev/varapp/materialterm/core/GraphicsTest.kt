package dev.varapp.materialterm.core

import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

private const val ESC = "\u001B"

/** Cells have 10×20 pixels. */
class GraphicsTest {
    private val replies = mutableListOf<String>()
    private val files = mutableMapOf<Pair<ImageLocation, String>, ByteArray>()
    private val time = TestTimeSource()

    private fun terminal(columns: Int = 10, rows: Int = 6, history: Int = 100, maxImageBytes: Long = 1_000_000) = Emulator(
        TerminalSize(columns, rows, 10, 20),
        TerminalPalette.Dark,
        history,
        object : Emulator.Listener {
            override fun reply(text: String) {
                replies += text.removePrefix("${ESC}_G").removeSuffix("$ESC\\")
            }

            override fun titleChanged(title: String) {}
            override fun progressChanged(progress: TerminalProgress?) {}
            override fun bell() {}
            override fun copy(text: String) {}
            override fun synchronizedUpdateChanged(active: Boolean) {}
            override fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int) =
                files[location to name]?.let { it.copyOfRange(offset.toInt(), minOf(it.size, offset.toInt() + maxLength)) }
        },
        maxImageBytes,
        time,
    )

    private fun Emulator.feed(text: String) = apply { feed(text.encodeToByteArray()) }
    private fun Emulator.graphics(keys: String, data: ByteArray = ByteArray(0)) = feed("${ESC}_G$keys;${Base64.encode(data)}$ESC\\")
    private fun Emulator.cursor() = frame().cursor!!.let { it.row to it.column }
    private fun Emulator.images() = frame().images
    private fun Emulator.rows() = images().map { it.cells.fromRow until it.cells.toRow }

    /** Opaque, and all of one colour. */
    private fun pixels(width: Int, height: Int, rgb: Int = 0xFF0000) =
        ByteArray(width * height * 3) { (rgb shr (16 - it % 3 * 8)).toByte() }

    private fun Emulator.show(keys: String, width: Int = 20, height: Int = 40, rgb: Int = 0xFF0000) =
        graphics("a=T,f=24,s=$width,v=$height,$keys", pixels(width, height, rgb))

    private fun replies() = replies.toList().also { replies.clear() }

    @Test
    fun tellsThatItKnowsImages() {
        val terminal = terminal()
        terminal.graphics("i=31,s=1,v=1,a=q,t=d,f=24", ByteArray(3))
        terminal.graphics("i=31,s=1,v=2,a=q,f=24", ByteArray(3))
        terminal.graphics("i=3,a=p")
        assertEquals(listOf("i=31;OK", "i=31;ENODATA:Expected 6 bytes, got 3", "i=3;ENOENT:There is no such image"), replies())
        terminal.graphics("a=q,i=1,e=T,U=1,C=1,z=-5,t=x,f=100")
        terminal.graphics("a=q,i=1,e=f,r=1,X=1,f=8")
        terminal.graphics("a=q,i=1,e=r,r=1")
        assertEquals(setOf("i=1", "e=T", "U=1", "C=1", "z=-5", "f=100"), replies[0].substringBefore(';').split(',').toSet())
        assertEquals(setOf("i=1", "e=f", "X=1", "r=1"), replies[1].substringBefore(';').split(',').toSet())
        assertEquals("i=1;OK", replies[2])
        assertTrue(terminal.images().isEmpty())
    }

    @Test
    fun repliesAsOftenAsAsked() {
        val terminal = terminal()
        terminal.show("")
        terminal.show("i=1,q=1")
        terminal.graphics("a=p,i=9,q=2")
        assertEquals(emptyList(), replies())
        terminal.graphics("a=p,i=9,q=1")
        terminal.graphics("a=p,i=1,p=4")
        terminal.graphics("a=p,i=1,I=4")
        terminal.graphics("a=r,i=1")
        assertEquals(listOf("i=9;ENOENT", "i=1,p=4;OK", "i=1,I=4;EINVAL", "i=1;EPERM"), replies().map { it.substringBefore(':') })
        terminal.show("I=7")
        val first = replies().single()
        terminal.show("I=7")
        val second = replies().single()
        assertTrue(Regex("i=\\d+,I=7;OK").matches(first))
        assertTrue(first != second)
    }

    @Test
    fun movesTheCursorBehindTheImage() {
        assertEquals(1 to 4, terminal().feed("ab").show("").cursor())
        assertEquals(0 to 2, terminal().feed("ab").show("C=1").cursor())
        val image = terminal().feed("ab").show("X=3,Y=1").images().single()
        assertEquals(PixelRect(23, 1, 20, 40), image.target)
        assertEquals(CellRect(0, 3, 2, 5), image.cells)
        // At the bottom that scrolls, and at the right edge it goes to the next row.
        val terminal = terminal(rows = 3).feed("a\r\n\n$ESC[3;9H").show("")
        assertEquals(2 to 0, terminal.cursor())
        assertEquals(0..1, terminal.rows().single())
        assertEquals(2L, terminal.frame().screenLine)
    }

    @Test
    fun scalesWithoutDistortion() {
        fun target(keys: String) = terminal().show("$keys,C=1").images().single().run { target to source }
        assertEquals(PixelRect(0, 0, 50, 100) to PixelRect(0, 0, 20, 40), target("c=5"))
        assertEquals(PixelRect(0, 0, 10, 20), target("r=1").first)
        assertEquals(PixelRect(15, 0, 20, 40), target("c=5,r=2").first)
        assertEquals(PixelRect(0, 0, 5, 10) to PixelRect(15, 30, 5, 10), target("x=15,y=30,w=99"))
        terminal().show("i=1,x=20")
        assertTrue("EINVAL" in replies.last())
    }

    @Test
    fun takesImagesInParts() {
        val data = Base64.encode(pixels(20, 40, 0x123456))
        val terminal = terminal()
        val parts = data.chunked(400)
        for ([index, part] in parts.withIndex()) {
            assertTrue(terminal.images().isEmpty())
            val keys = if (index == 0) "a=T,i=5,f=24,s=20,v=40," else ""
            terminal.feed("${ESC}_G${keys}m=${if (index < parts.lastIndex) 1 else 0};$part$ESC\\")
        }
        assertEquals(0xFF123456.toInt(), terminal.images().single().image.argbAt(19, 39))
        assertEquals(listOf("i=5;OK"), replies())

        // The program ended in the middle, and another one asks what the terminal can do.
        terminal.graphics("a=T,i=6,f=24,s=20,v=40,m=1", ByteArray(3))
        terminal.graphics("i=31,s=1,v=1,a=q,t=d,f=24", ByteArray(3))
        // Deleting stops it as well.
        terminal.graphics("a=T,i=6,f=24,s=1,v=2,m=1", ByteArray(3))
        terminal.graphics("a=d,d=i,i=99")
        terminal.graphics("m=0", ByteArray(3))
        assertEquals(listOf("i=31;OK"), replies())
        assertEquals(1, terminal.images().size)
    }

    /** Output arrives in pieces of any size, and some programs break long lines. */
    @Test
    fun readsCommandsThatAreSplitAnywhere() {
        val data = Base64.encode(pixels(2, 2, 0x123456)).chunked(5).joinToString("\r\n")
        val bytes = "a${ESC}_Ga=T,i=1,f=24,s=2,v=2,C=1;$data$ESC\\b_c".encodeToByteArray()
        for (split in 0..bytes.size) {
            val terminal = terminal()
            terminal.feed(bytes.copyOfRange(0, split))
            terminal.feed(bytes.copyOfRange(split, bytes.size))
            assertEquals("ab_c", terminal.frame().lines[0].text(), "$split")
            assertEquals(0xFF123456.toInt(), terminal.images().single().image.argbAt(1, 1), "$split")
        }
    }

    @Test
    fun readsFiles() {
        files[ImageLocation.SharedMemory to "/x"] = byteArrayOf(9, 9) + pixels(1, 1, 0x010203)
        val terminal = terminal()
        terminal.graphics("a=T,i=1,t=s,f=24,s=1,v=1,O=2", "/x".encodeToByteArray())
        assertEquals(0xFF010203.toInt(), terminal.images().single().image.argbAt(0, 0))
        // Whatever goes wrong, the program gets the same answer.
        files[ImageLocation.File to "/short"] = ByteArray(2)
        terminal.graphics("i=1,t=f,f=24,s=1,v=1", "/short".encodeToByteArray())
        terminal.graphics("i=1,t=f,f=100", "/short".encodeToByteArray())
        terminal.graphics("i=1,t=f,f=24,s=1,v=1", "/missing".encodeToByteArray())
        assertEquals(listOf("i=1;OK") + List(3) { "i=1;EBADF:Failed to read image file" }, replies())
    }

    @Test
    fun takesColoursFromThePalette() {
        val terminal = terminal()
        terminal.graphics("a=T,f=16,s=3,v=1", byteArrayOf(1, -1, 248.toByte(), -1, 2, 0x40))
        fun colors() = terminal.images().single().image.let { image -> List(3) { image.argbAt(it, 0) } }
        val palette = TerminalPalette.Dark
        assertEquals(
            listOf(palette.indexed[1], palette.background).map { it or (0xFF shl 24) } + (palette.indexed[2] or (0x40 shl 24)),
            colors(),
        )
        assertSame(terminal.images().single().image, terminal.images().single().image)
        terminal.feed("$ESC]4;1;#abcdef$ESC\\")
        assertEquals(0xFFABCDEF.toInt(), colors()[0])
    }

    @Test
    fun scrollsWithTheText() {
        val terminal = terminal(rows = 4).feed("a\r\n").show("C=1")
        assertEquals(listOf(1..2), terminal.rows())
        terminal.feed("$ESC[4;1H\n\n")
        assertEquals(listOf(0..0), terminal.rows())
        assertEquals(-20, terminal.images().single().target.y)
        terminal.feed("\n")
        assertTrue(terminal.images().isEmpty())
        terminal.scrollView(-3)
        assertEquals(listOf(1..2), terminal.rows())
        terminal.followOutput()
        // The history is gone, and the image with it.
        terminal.feed("$ESC[3J").scrollView(-3)
        assertTrue(terminal.images().isEmpty())
    }

    @Test
    fun scrollsWithoutAHistory() {
        val terminal = terminal(rows = 4).feed("$ESC[?1049h$ESC[2;1H").show("C=1")
        terminal.feed("$ESC[4;1H\n\n")
        assertEquals(listOf(0..0), terminal.rows())
        terminal.feed("$ESC[H${ESC}M")
        assertEquals(listOf(0..1), terminal.rows())
        terminal.feed("$ESC[?1049l")
        assertTrue(terminal.images().isEmpty())
        terminal.feed("$ESC[?1049h")
        assertTrue(terminal.images().isEmpty())
    }

    @Test
    fun staysInsideTheScrollingRegion() {
        // One is in the region, and the other only in part.
        val terminal = terminal().feed("$ESC[2;5r$ESC[3;1H").show("C=1,z=1").feed("$ESC[5;5H").show("C=1,z=2")
        terminal.feed("$ESC[5;1H\n\n")
        assertEquals(listOf(1..1, 4..5), terminal.rows())
        assertEquals(0, terminal.images()[0].target.y)
        terminal.feed("$ESC[2;1H${ESC}M${ESC}M")
        assertEquals(listOf(3..3, 4..5), terminal.rows())
        terminal.feed("$ESC[5;1H\n\n\n")
        assertEquals(listOf(4..5), terminal.rows())
        // Inserting and deleting lines is only about text.
        terminal.feed("$ESC[5;1H$ESC[2L$ESC[M")
        assertEquals(listOf(4..5), terminal.rows())
    }

    @Test
    fun keepsItsPlaceInARegionThatFillsTheHistory() {
        val terminal = terminal().feed("$ESC[1;4r$ESC[5;1H").show("C=1,z=1").feed("$ESC[1;1H").show("C=1,z=2")
        terminal.feed("$ESC[4;1H\n")
        assertEquals(1L, terminal.frame().screenLine)
        assertEquals(listOf(4..5, 0..0), terminal.rows())
        terminal.scrollView(-1)
        assertEquals(0..1, terminal.rows()[1])
    }

    @Test
    fun staysWithTheTextWhenTheSizeChanges() {
        val terminal = terminal().feed("abcdefghijklmno\r\nx").show("C=1").feed("\r\n\nend")
        assertEquals(listOf(2..3), terminal.rows())
        terminal.resize(TerminalSize(5, 6, 10, 20))
        assertEquals(listOf("abcde", "fghij", "klmno", "x", "", "end"), terminal.frame().lines.map { it.text() })
        assertEquals(CellRect(3, 5, 1, 3), terminal.images().single().cells)
        terminal.resize(TerminalSize(10, 6, 10, 20))
        assertEquals(CellRect(2, 4, 1, 3), terminal.images().single().cells)
        // Larger cells, so it needs fewer of them.
        terminal.resize(TerminalSize(10, 6, 20, 40))
        assertEquals(CellRect(2, 3, 1, 2), terminal.images().single().cells)
    }

    @Test
    fun deletes() {
        fun remaining(keys: String): List<Int> {
            val terminal = terminal()
            terminal.feed("$ESC[1;1H").show("i=1,C=1,z=1")
            terminal.feed("$ESC[1;5H").show("i=2,p=3,C=1,z=2").feed("$ESC[4;1H")
            terminal.graphics("a=p,i=2,p=4,C=1,z=3")
            terminal.graphics(keys)
            return terminal.images().map { it.z }
        }
        assertEquals(emptyList(), remaining("a=d"))
        assertEquals(listOf(2, 3), remaining("a=d,d=i,i=1"))
        assertEquals(listOf(1, 3), remaining("a=d,d=i,i=2,p=3"))
        assertEquals(listOf(1, 2), remaining("a=d,d=c"))
        assertEquals(listOf(1, 3), remaining("a=d,d=p,x=6,y=2"))
        assertEquals(listOf(1, 2, 3), remaining("a=d,d=q,x=6,y=2,z=1"))
        assertEquals(listOf(2), remaining("a=d,d=x,x=1"))
        assertEquals(listOf(1, 2), remaining("a=d,d=Y,y=5"))
        assertEquals(listOf(1, 3), remaining("a=d,d=z,z=2"))
        assertEquals(listOf(1), remaining("a=d,d=r,x=2,y=9"))
        assertEquals(emptyList(), terminal().show("").feed("$ESC[2J").images())
        assertEquals(1, terminal().show("").feed("$ESC[H$ESC[J").images().size)
    }

    @Test
    fun freesOnlyWhatItShould() {
        val terminal = terminal().show("i=1").show("i=2")
        terminal.graphics("a=p,i=2,p=1")
        replies()
        terminal.graphics("a=d,d=i,i=1")
        terminal.graphics("a=p,i=1")
        terminal.graphics("a=d,d=I,i=1")
        terminal.graphics("a=p,i=1")
        terminal.graphics("a=d,d=I,i=2,p=1")
        terminal.graphics("a=p,i=2")
        assertEquals(listOf("i=1;OK", "i=1;ENOENT", "i=2;OK"), replies().map { it.substringBefore(':') })
    }

    @Test
    fun replacesPlacementsAndImages() {
        val terminal = terminal().show("i=1,p=1,C=1")
        terminal.feed("$ESC[3;1H").graphics("a=p,i=1,p=1,C=1")
        assertEquals(listOf(2..3), terminal.rows())
        terminal.graphics("i=1,f=24,s=1,v=1", ByteArray(3))
        assertTrue(terminal.images().isEmpty())
    }

    @Test
    fun forgetsOldImagesWhenItHasTooMany() {
        val terminal = terminal(maxImageBytes = 10_000)
        terminal.show("i=1,C=1").graphics("i=2,f=24,s=20,v=40", pixels(20, 40))
        terminal.show("i=3,C=1").show("i=4,C=1")
        replies()
        for (id in 1..4) terminal.graphics("a=p,i=$id,C=1")
        assertEquals(listOf("i=1;OK", "i=2;ENOENT", "i=3;OK", "i=4;OK"), replies().map { it.substringBefore(':') })
        terminal.show("i=5,C=1", width = 100, height = 100)
        assertEquals("EFBIG", replies().single().substringAfter(';').substringBefore(':'))
    }

    @Test
    fun showsPlaceholders() {
        val cell = "\uDBFB\uDEEE"
        val terminal = terminal().show("i=42,U=1,c=4,r=2,q=2", width = 20, height = 20)
        assertEquals(0 to 0, terminal.cursor())
        assertTrue(terminal.images().isEmpty())
        terminal.feed("x$ESC[38;5;42m$cell\u0305$cell$cell$cell\r\n $cell\u030D\u0305$cell\u030D$cell$cell$ESC[m")
        val image = terminal.images().single()
        assertEquals(CellRect(0, 2, 1, 5), image.cells)
        assertEquals(PixelRect(10, 0, 40, 40), image.target)
        assertEquals(ImageLayer.BelowText, image.layer)
        // Only a part of it, and it moves with the text.
        terminal.feed("$ESC[H$ESC[L$ESC[3;1H$ESC[K")
        assertEquals(CellRect(1, 2, 1, 5), terminal.images().single().cells)
        terminal.feed("$ESC[2J")
        assertTrue(terminal.images().isEmpty())
        terminal.feed("$ESC[H$ESC[38;5;42m$cell\u030D\u030E$ESC[m")
        assertEquals(PixelRect(-20, -20, 40, 40), terminal.images().single().target)
        terminal.feed("$ESC[H$ESC[38;5;42m$cell\u0305\u0305\u030E$ESC[m")
        assertTrue(terminal.images().isEmpty())
        terminal.show("i=${42 + (2 shl 24)},U=1,c=1,r=1,q=2")
        assertEquals(1, terminal.images().size)
    }

    /** All marks have to join the character before them, or there would be gaps in an image. */
    @Test
    fun knowsAllMarksOfPlaceholders() {
        val terminal = terminal(columns = 5).show("i=1,U=1,c=297,r=297,q=2", width = 297, height = 297)
        terminal.feed("$ESC[H$ESC[38;5;1m\uDBFB\uDEEE\uD834\uDE44\uD834\uDE44")
        assertEquals(PixelRect(-2960, -5920 + (297 * 20 - 2970) / 2, 2970, 2970), terminal.images().single().target)
        assertEquals(0 to 1, terminal.cursor())
    }

    @Test
    fun placesImagesRelativeToOthers() {
        val terminal = terminal().feed("$ESC[2;2H").show("i=1,p=1,C=1,z=1").feed("$ESC[6;1H")
        terminal.show("i=2,p=1,P=1,Q=1,H=3,V=-1,z=2", height = 20)
        terminal.graphics("a=p,i=2,p=2,P=2,Q=1,H=1,V=3,z=3")
        assertEquals(5 to 0, terminal.cursor())
        assertEquals(listOf(CellRect(1, 3, 1, 3), CellRect(0, 1, 4, 6), CellRect(3, 4, 5, 7)), terminal.images().map { it.cells })
        replies()
        terminal.graphics("a=p,i=1,p=1,P=2,Q=2")
        terminal.graphics("a=p,i=1,p=5,P=2,Q=9")
        terminal.graphics("a=p,i=1,p=5,P=2,U=1")
        assertEquals(listOf("ECYCLE", "ENOPARENT", "EINVAL"), replies().map { it.substringAfter(';').substringBefore(':') })
        terminal.feed("\n")
        assertEquals(listOf(0..1, 2..2), terminal.rows())
        terminal.graphics("a=d,d=i,i=1")
        assertTrue(terminal.images().isEmpty())
        terminal.graphics("a=p,i=2")
        assertTrue("ENOENT" in replies.last())
    }

    @Test
    fun playsAnimations() {
        val terminal = terminal().show("i=1,C=1", 2, 1, rgb = 0x010101)
        fun color(x: Int = 0) = terminal.images().single().image.argbAt(x, 0) and 0xFFFFFF
        // The second is based on the first, and the third is never seen but is the base of the fourth.
        terminal.graphics("a=f,i=1,f=24,s=1,v=1,c=1,z=50", pixels(1, 1, 0x020202))
        terminal.graphics("a=f,i=1,f=24,s=2,v=1,z=-1", pixels(2, 1, 0x030303))
        terminal.graphics("a=f,i=1,f=24,s=1,v=1,x=1,c=3", pixels(1, 1, 0x040404))
        assertNull(terminal.untilNextImage())
        terminal.graphics("a=a,i=1,r=1,z=100,s=3,v=2")
        assertEquals(0x010101, color())
        assertEquals(100.milliseconds, terminal.untilNextImage())
        time += 99.milliseconds
        assertFalse(terminal.animate())
        time += 1.milliseconds
        assertTrue(terminal.animate())
        assertEquals(0x020202 to 0x010101, color() to color(1))
        assertEquals(50.milliseconds, terminal.untilNextImage())
        time += 50.milliseconds
        assertTrue(terminal.animate())
        assertEquals(0x030303 to 0x040404, color() to color(1))
        // It should play only once.
        time += 40.milliseconds
        assertFalse(terminal.animate())
        assertNull(terminal.untilNextImage())
        terminal.graphics("a=a,i=1,c=1")
        assertEquals(0x010101, color())
    }

    @Test
    fun changesFrames() {
        val terminal = terminal().show("i=1,C=1", 2, 1, rgb = 0)
        val before = terminal.images().single().image
        assertSame(before, terminal.images().single().image)
        terminal.graphics("a=f,i=1,r=1,f=32,s=1,v=1,x=1", byteArrayOf(-1, 0, 0, 0x33))
        val after = terminal.images().single().image
        assertNotSame(before, after)
        assertEquals(listOf(0xFF000000.toInt(), 0xFF330000.toInt()), List(2) { after.argbAt(it, 0) })
        assertEquals(0xFF000000.toInt(), before.argbAt(1, 0))

        terminal.graphics("a=f,i=1,f=24,s=2,v=1", pixels(2, 1, 0x00FF00))
        terminal.graphics("a=c,i=1,r=2,c=1,w=1,X=1")
        assertEquals(0xFF00FF00.toInt(), terminal.images().single().image.argbAt(0, 0))
        replies()
        terminal.graphics("a=c,i=1,r=1,c=1")
        terminal.graphics("a=c,i=1,r=1,c=2,x=1")
        terminal.graphics("a=c,i=1,r=1,c=7")
        assertEquals(listOf("EINVAL", "EINVAL", "ENOENT"), replies().map { it.substringAfter(';').substringBefore(':') })
        terminal.graphics("a=d,d=f,i=1,r=1")
        assertEquals(0xFF00FF00.toInt(), terminal.images().single().image.argbAt(1, 0))
    }

    @Test
    fun reusesImagesAcrossAnimationLoops() {
        val terminal = terminal().show("i=1,C=1", 2, 1, rgb = 0x112233)
        terminal.graphics("a=f,i=1,f=24,s=2,v=1,z=50,X=1", pixels(2, 1, 0x445566))
        terminal.graphics("a=a,i=1,r=1,z=50,s=3,v=1")
        val firstLoopFrame1 = terminal.images().single().image
        time += 50.milliseconds
        assertTrue(terminal.animate())
        val firstLoopFrame2 = terminal.images().single().image
        assertNotSame(firstLoopFrame1, firstLoopFrame2)
        time += 50.milliseconds
        assertTrue(terminal.animate())
        assertSame(firstLoopFrame1, terminal.images().single().image)
        time += 50.milliseconds
        assertTrue(terminal.animate())
        assertSame(firstLoopFrame2, terminal.images().single().image)
        val rgba = ByteArray(2 * 1 * 4)
        firstLoopFrame2.copyRgbaTo(rgba)
        assertEquals(listOf(0x44.toByte(), 0x55.toByte(), 0x66.toByte(), (-1).toByte()), rgba.take(4))
    }

    @Test
    fun ignoresMoreFlagOnSharedMemoryAndReplacesCoveredAnonymousFrames() {
        val terminal = terminal()
        files[ImageLocation.SharedMemory to "/frame"] = pixels(20, 40, 0x112233)
        // mpv --vo=kitty --vo-kitty-use-shm=yes sends m=1 with t=s and no trailing m=0.
        terminal.graphics("a=T,t=s,f=24,s=20,v=40,C=1,q=2,m=1", "/frame".encodeToByteArray())
        assertEquals(1, terminal.images().size)
        assertEquals(0xFF112233.toInt(), terminal.images().single().image.argbAt(0, 0))

        // Stacking anonymous opaque frames at the same cell replaces the covered frame instead of accumulating.
        files[ImageLocation.SharedMemory to "/frame"] = pixels(20, 40, 0x445566)
        terminal.graphics("a=T,t=s,f=24,s=20,v=40,C=1,q=2,m=1", "/frame".encodeToByteArray())
        assertEquals(1, terminal.images().size)
        assertEquals(0xFF445566.toInt(), terminal.images().single().image.argbAt(0, 0))

        // Translucent f=32 images on top do not cull the opaque frame underneath.
        terminal.graphics("a=T,f=32,s=20,v=40,C=1,q=2", ByteArray(20 * 40 * 4) { if (it % 4 == 3) 128.toByte() else -1 })
        assertEquals(2, terminal.images().size)
    }

    @Test
    fun survivesNoise() {
        val random = Random(2)
        val keys = "afqtsvSOiIpomNxywhXYcrCUzPQHVd"
        repeat(300) {
            val terminal = terminal(1 + random.nextInt(12), 1 + random.nextInt(6), history = random.nextInt(8))
            repeat(150) {
                when (random.nextInt(6)) {
                    0 -> terminal.feed(listOf("\n\n", "abc", "$ESC[2J", "$ESC[H", "${ESC}M", "$ESC[2;4r", "$ESC[?1049h", "$ESC[?1049l", "$ESC[3J").random(random))
                    1 -> terminal.resize(TerminalSize(1 + random.nextInt(12), 1 + random.nextInt(6), random.nextInt(9), random.nextInt(9)))
                    2 -> terminal.scrollView(random.nextInt(-9, 9))
                    3 -> terminal.show("i=${random.nextInt(4)},p=${random.nextInt(3)},c=${random.nextInt(3)}", 1 + random.nextInt(30), 1 + random.nextInt(90))
                    else -> {
                        val command = List(random.nextInt(8)) {
                            val key = keys.random(random)
                            val value = when (key) {
                                'a' -> "tTqpdfac".random(random)
                                'd' -> "aAiInNcCfFpPqQrRxXyYzZ".random(random)
                                't' -> "df".random(random)
                                'o' -> 'z'
                                'f' -> listOf(8, 16, 24, 32, 100).random(random)
                                else -> if (random.nextInt(9) == 0) random.nextInt() else random.nextInt(5)
                            }
                            "$key=$value"
                        }
                        terminal.graphics(command.joinToString(","), random.nextBytes(random.nextInt(100)))
                    }
                }
                time += 20.milliseconds
                terminal.animate()
                for (image in terminal.images()) {
                    assertTrue(image.cells.toRow <= terminal.size.rows && image.cells.toColumn <= terminal.size.columns)
                    assertTrue(image.source.x + image.source.width <= image.image.width)
                }
                assertNotNull(terminal.frame())
            }
        }
    }
}
