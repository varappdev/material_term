package dev.varapp.materialterm.core

/**
 * The keys that don't simply stand for a character, and those of the number pad. [code] and [final] are how the
 * keyboard protocol of kitty writes them.
 */
enum class TerminalKey(internal val code: Int, internal val final: Char = 'u') {
    Enter(13), Tab(9), Backspace(127), Escape(27),
    Up(1, 'A'), Down(1, 'B'), Right(1, 'C'), Left(1, 'D'), Home(1, 'H'), End(1, 'F'),
    Insert(2, '~'), Delete(3, '~'), PageUp(5, '~'), PageDown(6, '~'),
    F1(1, 'P'), F2(1, 'Q'), F3(13, '~'), F4(1, 'S'), F5(15, '~'), F6(17, '~'),
    F7(18, '~'), F8(19, '~'), F9(20, '~'), F10(21, '~'), F11(23, '~'), F12(24, '~'),

    Keypad0(57399), Keypad1(57400), Keypad2(57401), Keypad3(57402), Keypad4(57403),
    Keypad5(57404), Keypad6(57405), Keypad7(57406), Keypad8(57407), Keypad9(57408),
    KeypadDecimal(57409), KeypadDivide(57410), KeypadMultiply(57411), KeypadSubtract(57412), KeypadAdd(57413),
    KeypadEnter(57414),

    Menu(57363), PrintScreen(57361), Pause(57362),
    CapsLock(57358), ScrollLock(57359), NumLock(57360),
    ShiftLeft(57441), CtrlLeft(57442), AltLeft(57443), MetaLeft(57444),
    ShiftRight(57447), CtrlRight(57448), AltRight(57449), MetaRight(57450);

    /** Whether it only changes what other keys do. */
    val isModifier: Boolean get() = this >= CapsLock

    /** Whether it types a character, unlike the other keys here. */
    val isCharacter: Boolean get() = this in Keypad0..KeypadAdd
}

/** [meta] is the key with the logo of Windows or Apple. */
data class KeyModifiers(
    val shift: Boolean = false,
    val alt: Boolean = false,
    val ctrl: Boolean = false,
    val meta: Boolean = false,
    val capsLock: Boolean = false,
    val numLock: Boolean = false,
) {
    /** The way xterm counts them. It doesn't know the others. */
    internal val code: Int get() = (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

    /** The way kitty counts them, without those that stay on. */
    internal val heldCode: Int get() = code + if (meta) 8 else 0
    internal val lockCode: Int get() = (if (capsLock) 64 else 0) + (if (numLock) 128 else 0)

    companion object {
        val None = KeyModifiers()
    }
}

enum class KeyAction { Press, Repeat, Release }

/**
 * Something that happened to a key. It is either a [key], or one that stands for the character [codePoint]. Those
 * of the number pad that type a character have both. The numbers are 0 if they aren't known.
 */
data class TerminalKeyEvent(
    val key: TerminalKey? = null,
    /** What the key types without any modifiers. */
    val codePoint: Int = 0,
    /** What it types with Shift. */
    val shiftedCodePoint: Int = 0,
    /** What the key types on an American keyboard, for shortcuts in other alphabets. */
    val baseCodePoint: Int = 0,
    val modifiers: KeyModifiers = KeyModifiers.None,
    val action: KeyAction = KeyAction.Press,
    /** What was typed with it. Empty for shortcuts. */
    val text: String = "",
) {
    /** Whether programs get it even if they don't use the keyboard protocol of kitty. */
    val hasClassicForm: Boolean
        get() = InputEncoder.classicKey(this, applicationCursor = false, newLineMode = false).isNotEmpty()
}

/**
 * What a program wants to know about keys, in the keyboard protocol of kitty:
 * https://sw.kovidgoyal.net/kitty/keyboard-protocol/. Programs stack their choice on that of whoever started them.
 */
internal class KeyboardModes {
    private val stack = ArrayDeque(listOf(0))
    val flags: Int get() = stack.last()

    fun push(flags: Int) {
        if (stack.size == MAX_DEPTH) stack.removeFirst()
        stack.addLast(flags and ALL_FLAGS)
    }

    fun pop(count: Int) {
        repeat(count.coerceAtMost(stack.size)) { stack.removeLast() }
        if (stack.isEmpty()) stack.addLast(0)
    }

    fun change(flags: Int, how: Int) {
        val changed = when (how) {
            1 -> flags
            2 -> this.flags or flags
            3 -> this.flags and flags.inv()
            else -> return
        }
        stack[stack.lastIndex] = changed and ALL_FLAGS
    }

    fun clear() = pop(MAX_DEPTH)

    companion object {
        /** Escape and shortcuts look different from everything else. */
        const val DISAMBIGUATE = 1
        const val REPORT_ACTIONS = 2
        const val REPORT_ALTERNATES = 4

        /** Even those that type text, and the modifiers. */
        const val REPORT_ALL_KEYS = 8
        const val REPORT_TEXT = 16
        private const val ALL_FLAGS = 31
        private const val MAX_DEPTH = 16

        /** The other flags mean nothing without one of these. */
        fun isEnhanced(flags: Int) = flags and (DISAMBIGUATE or REPORT_ACTIONS or REPORT_ALL_KEYS) != 0
    }
}

enum class MouseButton(internal val code: Int) {
    Left(0), Middle(1), Right(2), None(3),
    WheelUp(64), WheelDown(65), WheelLeft(66), WheelRight(67),
    Back(128), Forward(129),
}

enum class MouseAction { Press, Release, Move }

/** An event of the mouse. [column] and [row] count from 0, and so do the pixels [x] and [y] of the terminal. */
data class TerminalMouseEvent(
    val action: MouseAction,
    val button: MouseButton,
    val column: Int,
    val row: Int,
    val modifiers: KeyModifiers = KeyModifiers.None,
    val x: Int = 0,
    val y: Int = 0,
)

internal enum class MouseTracking { Off, Clicks, Drags, Moves }

/** How to write the events. The old way can't count further than 223, and [SgrPixels] has pixels instead of cells. */
internal enum class MouseEncoding { Old, Sgr, SgrPixels }

internal object InputEncoder {
    private const val ESC = "\u001B"

    /** Empty if the program didn't ask for this event. */
    fun key(event: TerminalKeyEvent, flags: Int, applicationCursor: Boolean, newLineMode: Boolean): String {
        if (!KeyboardModes.isEnhanced(flags)) return classicKey(event, applicationCursor, newLineMode)
        val key = event.key
        val modifiers = event.modifiers
        val reportsAll = flags has KeyboardModes.REPORT_ALL_KEYS
        val isRelease = event.action == KeyAction.Release
        if (isRelease && !(flags has KeyboardModes.REPORT_ACTIONS)) return ""
        if (!reportsAll) {
            if (key != null && key.isModifier) return ""
            if (event.text.isNotEmpty() && !isRelease) return event.text
            // These stay as they are, so that a shell is still usable after a program forgot to clean up.
            if (key == TerminalKey.Enter || key == TerminalKey.Tab || key == TerminalKey.Backspace) {
                if (isRelease) return ""
                if (modifiers.heldCode == 0) return classicKey(event, applicationCursor, newLineMode)
            }
            val isAmbiguous = key == null || key.final == 'u'
            if (isAmbiguous && !isRelease && !(flags has KeyboardModes.DISAMBIGUATE)) {
                return classicKey(event, applicationCursor, newLineMode)
            }
        }
        val number = key?.code ?: event.codePoint
        if (number == 0) return ""

        val isCharacter = key == null || key.isCharacter
        val modifierCode = modifiers.heldCode + if (isCharacter && !reportsAll) 0 else modifiers.lockCode
        val action = if (flags has KeyboardModes.REPORT_ACTIONS) event.action else KeyAction.Press
        val text = if (reportsAll && flags has KeyboardModes.REPORT_TEXT && !isRelease) codePoints(event.text) else ""
        return buildString {
            append(ESC).append('[')
            val hasModifiers = modifierCode != 0 || action != KeyAction.Press
            if (number != 1 || hasModifiers || text.isNotEmpty()) append(number)
            if (key == null && flags has KeyboardModes.REPORT_ALTERNATES) {
                val shifted = event.shiftedCodePoint.takeIf { modifiers.shift && it != 0 && it != number }
                val base = event.baseCodePoint.takeIf { it != 0 && it != number }
                if (shifted != null || base != null) append(':').append(shifted ?: "")
                if (base != null) append(':').append(base)
            }
            if (hasModifiers) append(';').append(modifierCode + 1) else if (text.isNotEmpty()) append(';')
            if (action != KeyAction.Press) append(':').append(action.ordinal + 1)
            if (text.isNotEmpty()) append(';').append(text)
            append(key?.final ?: 'u')
        }
    }

    /** Text that no key is known for, from an input method for example. */
    fun text(text: String, flags: Int): String {
        val isReported = flags has KeyboardModes.REPORT_ALL_KEYS && flags has KeyboardModes.REPORT_TEXT
        return if (isReported && text.isNotEmpty() && text.none { it.isISOControl() }) "$ESC[0;;${codePoints(text)}u" else text
    }

    private infix fun Int.has(flag: Int) = this and flag != 0

    private fun codePoints(text: String): String = buildString {
        var index = 0
        while (index < text.length) {
            val high = text[index++]
            val isPair = high.isHighSurrogate() && index < text.length && text[index].isLowSurrogate()
            if (isNotEmpty()) append(':')
            append(if (isPair) 0x10000 + ((high.code - 0xD800) shl 10) + (text[index++].code - 0xDC00) else high.code)
        }
    }

    /** The way that terminals have always done it. Empty if there is none for this event. */
    fun classicKey(event: TerminalKeyEvent, applicationCursor: Boolean, newLineMode: Boolean): String {
        val modifiers = event.modifiers
        return when {
            event.action == KeyAction.Release -> ""
            event.text.isNotEmpty() -> event.text
            event.key != null && !event.key.isCharacter -> classicKey(event.key, modifiers, applicationCursor, newLineMode)
            modifiers.ctrl -> when (val base = (if (event.baseCodePoint != 0) event.baseCodePoint else event.codePoint).toChar()) {
                in 'a'..'z', ' ', '[', '\\', ']', '/' -> character(base, modifiers)
                '-' -> character('_', modifiers)
                '2' -> character('@', modifiers)
                else -> ""
            }
            event.codePoint == 0 -> ""
            else -> buildString {
                if (modifiers.alt) append(ESC)
                appendCodePoint(if (modifiers.shift && event.shiftedCodePoint != 0) event.shiftedCodePoint else event.codePoint)
            }
        }
    }

    private fun StringBuilder.appendCodePoint(codePoint: Int) {
        if (codePoint < 0x10000) {
            append(codePoint.toChar())
        } else {
            append((0xD800 + ((codePoint - 0x10000) shr 10)).toChar())
            append((0xDC00 + (codePoint and 0x3FF)).toChar())
        }
    }

    private fun classicKey(key: TerminalKey, modifiers: KeyModifiers, applicationCursor: Boolean, newLineMode: Boolean): String {
        val alt = if (modifiers.alt) ESC else ""
        return when (key) {
            TerminalKey.Enter, TerminalKey.KeypadEnter -> alt + if (newLineMode) "\r\n" else "\r"
            TerminalKey.Tab -> if (modifiers.shift) "$ESC[Z" else "$alt\t"
            TerminalKey.Backspace -> alt + if (modifiers.ctrl) "\b" else "\u007F"
            TerminalKey.Escape -> alt + ESC
            TerminalKey.Up -> cursorKey('A', modifiers, applicationCursor)
            TerminalKey.Down -> cursorKey('B', modifiers, applicationCursor)
            TerminalKey.Right -> cursorKey('C', modifiers, applicationCursor)
            TerminalKey.Left -> cursorKey('D', modifiers, applicationCursor)
            TerminalKey.Home -> cursorKey('H', modifiers, applicationCursor)
            TerminalKey.End -> cursorKey('F', modifiers, applicationCursor)
            TerminalKey.F1 -> cursorKey('P', modifiers, true)
            TerminalKey.F2 -> cursorKey('Q', modifiers, true)
            TerminalKey.F3 -> cursorKey('R', modifiers, true)
            TerminalKey.F4 -> cursorKey('S', modifiers, true)
            TerminalKey.Insert -> numberedKey(2, modifiers)
            TerminalKey.Delete -> numberedKey(3, modifiers)
            TerminalKey.PageUp -> numberedKey(5, modifiers)
            TerminalKey.PageDown -> numberedKey(6, modifiers)
            TerminalKey.F5 -> numberedKey(15, modifiers)
            TerminalKey.F6 -> numberedKey(17, modifiers)
            TerminalKey.F7 -> numberedKey(18, modifiers)
            TerminalKey.F8 -> numberedKey(19, modifiers)
            TerminalKey.F9 -> numberedKey(20, modifiers)
            TerminalKey.F10 -> numberedKey(21, modifiers)
            TerminalKey.F11 -> numberedKey(23, modifiers)
            TerminalKey.F12 -> numberedKey(24, modifiers)
            else -> ""
        }
    }

    private fun cursorKey(final: Char, modifiers: KeyModifiers, application: Boolean): String = when {
        modifiers.code != 0 -> "$ESC[1;${modifiers.code + 1}$final"
        application -> "${ESC}O$final"
        else -> "$ESC[$final"
    }

    private fun numberedKey(number: Int, modifiers: KeyModifiers): String =
        if (modifiers.code != 0) "$ESC[$number;${modifiers.code + 1}~" else "$ESC[$number~"

    /** A character that was typed while Ctrl or Alt was held. */
    fun character(character: Char, modifiers: KeyModifiers): String {
        val typed = if (modifiers.ctrl) control(character) else character
        return if (modifiers.alt) "$ESC$typed" else typed.toString()
    }

    private fun control(character: Char): Char = when (character) {
        in 'a'..'z' -> character - 0x60
        in '@'..'_' -> character - 0x40
        ' ' -> '\u0000'
        '/' -> '\u001F'
        '?' -> '\u007F'
        else -> character
    }

    fun paste(text: String, bracketed: Boolean): String {
        val lines = text.replace("\r\n", "\r").replace('\n', '\r')
        if (!bracketed) return lines
        // Without its escape characters the text can't end the brackets early and go on as if it was typed.
        return "$ESC[200~${lines.replace(ESC, "")}$ESC[201~"
    }

    /** Null if the program didn't ask for this event. */
    fun mouse(event: TerminalMouseEvent, tracking: MouseTracking, encoding: MouseEncoding): ByteArray? {
        val isWanted = when {
            tracking == MouseTracking.Off -> false
            event.action != MouseAction.Move -> true
            event.button == MouseButton.None -> tracking == MouseTracking.Moves
            else -> tracking >= MouseTracking.Drags
        }
        if (!isWanted) return null
        val flags = (event.modifiers.code shl 2) + if (event.action == MouseAction.Move) 32 else 0
        if (encoding != MouseEncoding.Old) {
            val final = if (event.action == MouseAction.Release) 'm' else 'M'
            val (x, y) = if (encoding == MouseEncoding.SgrPixels) event.x to event.y else event.column to event.row
            return "$ESC[<${event.button.code + flags};${x + 1};${y + 1}$final".encodeToByteArray()
        }
        // The old encoding has one byte for each number, and doesn't tell which button was released.
        if (event.column > 222 || event.row > 222) return null
        val button = if (event.action == MouseAction.Release) MouseButton.None.code else event.button.code
        return "$ESC[M".encodeToByteArray() +
            byteArrayOf((32 + button + flags).toByte(), (33 + event.column).toByte(), (33 + event.row).toByte())
    }
}
