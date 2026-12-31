package net.hlan.sushi.terminal

import net.hlan.sushi.TerminalView
import org.connectbot.terminal.VTermKey

/**
 * A key of the terminal's on-screen row.
 *
 * [legacySequence] is what the line-buffer terminal sends for it, always the same bytes.
 * [emulatorKey] is the key the emulator is told was pressed; the emulator picks the bytes, which
 * depend on the modes the running program has set (a full-screen program switches the cursor
 * keys to their application forms, for one).
 */
enum class TerminalKey(val legacySequence: String, val emulatorKey: Int) {
    ENTER(TerminalView.ENTER, VTermKey.ENTER),
    TAB("\t", VTermKey.TAB),
    BACKSPACE("\b", VTermKey.BACKSPACE),
    UP(TerminalView.CURSOR_UP, VTermKey.UP),
    DOWN(TerminalView.CURSOR_DOWN, VTermKey.DOWN),
}
