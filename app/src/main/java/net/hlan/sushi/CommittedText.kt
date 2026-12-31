package net.hlan.sushi

/**
 * What text committed by an input method becomes on its way to the shell.
 *
 * A keyboard commits more than single keystrokes: its own clipboard strip, a voice transcript
 * or a swipe can hand over several lines at once. Every line break in that text is the Enter key
 * as far as a terminal is concerned, so each one is sent as [TerminalView.ENTER] — CR, the byte
 * the Enter key itself sends, and what other terminals put in place of the line breaks of pasted
 * text.
 *
 * The breaks used to be removed whenever they came with other characters, which turned `ls\n`
 * into `ls` with nothing to run it and `a\nb` into `ab`.
 */
object CommittedText {

    /** [text] with every line break — LF, CR or CRLF — as one [TerminalView.ENTER]. */
    fun toShellInput(text: String): String =
        text.replace("\r\n", TerminalView.ENTER)
            .replace("\n", TerminalView.ENTER)
}
