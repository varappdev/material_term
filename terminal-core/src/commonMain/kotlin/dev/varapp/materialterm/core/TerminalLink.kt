package dev.varapp.materialterm.core

/**
 * What a program has attached to some text with OSC 8. Two of them are equal if they are parts of one link. The
 * program tells that by giving them the same [id], or by writing their text in one go.
 */
class TerminalLink internal constructor(val uri: String, private val id: String?) {
    override fun equals(other: Any?): Boolean =
        this === other || other is TerminalLink && id != null && id == other.id && uri == other.uri

    override fun hashCode(): Int = uri.hashCode()
}
