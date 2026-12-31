package net.hlan.sushi.terminal

/**
 * What [net.hlan.sushi.TerminalActivity] needs from the thing that shows a session, so the
 * activity runs the same connection code over the line-buffer `TerminalView` and over the
 * terminal emulator.
 */
interface TerminalDisplay {
    /** Shows a chunk of the session's output. Chunks appear in call order; any thread may call. */
    fun appendOutput(chunk: String)

    /** Shows one of the app's own status lines on a line of its own. Main thread. */
    fun appendStatusLine(line: String)

    /** The session so far as text, for the saved session log. */
    fun transcript(): String

    /** Whether the display takes typed input. Main thread. */
    fun setInputEnabled(enabled: Boolean)

    /** Moves input focus to the display. Main thread. */
    fun focusInput()
}
