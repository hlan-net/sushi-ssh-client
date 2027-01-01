package net.hlan.sushi.terminal

import net.hlan.sushi.TerminalView

/** [TerminalDisplay] over the line-buffer [TerminalView]. */
class LegacyTerminalDisplay(private val view: TerminalView) : TerminalDisplay {
    override fun appendOutput(chunk: String) {
        view.post { view.appendLog(chunk) }
    }

    override fun appendStatusLine(line: String) {
        view.appendLogLine(line)
    }

    override fun transcript(): String = view.getRawText()

    override fun setInputEnabled(enabled: Boolean) {
        view.isEnabled = enabled
    }

    override fun focusInput() {
        view.requestFocus()
    }
}
