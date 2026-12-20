package dev.varapp.materialterm.core

/** How far the program is with its work, as it reports with OSC 9;4. */
data class TerminalProgress(
    /** From 0 to 1, or null if the program doesn't know how much there is to do. */
    val fraction: Float?,
    val status: Status = Status.Running,
) {
    enum class Status { Running, Paused, Failed }
}
