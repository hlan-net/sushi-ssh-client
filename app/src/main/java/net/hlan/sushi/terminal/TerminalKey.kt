package net.hlan.sushi.terminal

import net.hlan.sushi.TerminalView
import org.connectbot.terminal.VTermKey

/**
 * A key of the on-screen key rows. The line-buffer terminal sends [legacySequence] as it is; the
 * emulator is handed [emulatorKey] and encodes it for the mode the running program has set
 * (application cursor keys, for one).
 */
enum class TerminalKey(val legacySequence: String, val emulatorKey: Int) {
    ENTER(TerminalView.ENTER, VTermKey.ENTER),
    TAB("\t", VTermKey.TAB),
    BACKSPACE("\b", VTermKey.BACKSPACE),
    ESCAPE("\u001b", VTermKey.ESCAPE),
    UP(TerminalView.CURSOR_UP, VTermKey.UP),
    DOWN(TerminalView.CURSOR_DOWN, VTermKey.DOWN),
    LEFT("\u001b[D", VTermKey.LEFT),
    RIGHT("\u001b[C", VTermKey.RIGHT)
}
