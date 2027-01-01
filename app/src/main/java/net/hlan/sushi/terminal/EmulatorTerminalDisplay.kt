package net.hlan.sushi.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import net.hlan.sushi.TerminalBuffer
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

/**
 * [TerminalDisplay] over a real terminal emulator (ConnectBot's termlib, libvterm underneath):
 * a grid of cells with cursor addressing, scroll regions and the alternate screen, so
 * full-screen programs draw as they do in any other terminal.
 *
 * The emulator also produces input: a key press it encodes for the running program, and its
 * answers to the program's own queries (cursor position, device attributes). Both leave through
 * [onInput] and must reach the session in order.
 *
 * @param onInput receives what the emulator wants written to the session.
 * @param onResize receives the grid size whenever the screen's layout changes it, for the PTY.
 */
class EmulatorTerminalDisplay(
    val palette: TerminalPalette,
    private val onInput: (String) -> Unit,
    private val onResize: (columns: Int, rows: Int) -> Unit,
) : TerminalDisplay {

    // The emulator keeps cells, not text, so the session log is kept beside it in the same
    // line buffer the legacy terminal logs from. Guarded by [mirror] itself: output arrives on
    // the session's reader thread, status lines on the main thread.
    private val mirror = TerminalBuffer()

    // Guarded by [mirror] too. The emulator's native state is freed by close(), while the
    // session's reader thread may still be delivering output.
    private var closed = false

    val focusRequester = FocusRequester()

    var acceptsInput by mutableStateOf(false)
        private set

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        defaultForeground = Color(palette.foreground),
        defaultBackground = Color(palette.background),
        onKeyboardInput = { bytes -> onInput(String(bytes, Charsets.UTF_8)) },
        onResize = { dimensions -> onResize(dimensions.columns, dimensions.rows) },
        maxScrollbackLines = SCROLLBACK_LINES,
    ).also { it.applyColorScheme(palette.ansi, palette.foreground, palette.background) }

    val columns: Int get() = emulator.dimensions.columns
    val rows: Int get() = emulator.dimensions.rows

    override fun appendOutput(chunk: String) {
        if (chunk.isEmpty()) return
        synchronized(mirror) {
            if (closed) return
            mirror.append(chunk)
            emulator.writeInput(chunk.toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * The app's own remarks go to the session log only. On this screen the status bar says what
     * state the session is in, and the grid belongs to the program running in it: a line
     * written into it would land in the middle of whatever that program has drawn.
     */
    override fun appendStatusLine(line: String) {
        synchronized(mirror) {
            if (!closed) mirror.appendLine(line)
        }
    }

    override fun transcript(): String = synchronized(mirror) { mirror.text }

    override fun setInputEnabled(enabled: Boolean) {
        acceptsInput = enabled
    }

    override fun focusInput() {
        // Fails when the screen is not composed yet; the first tap focuses it then.
        runCatching { focusRequester.requestFocus() }
    }

    /** Presses [key], with Ctrl held when [ctrl] is set. */
    fun pressKey(key: TerminalKey, ctrl: Boolean = false) {
        synchronized(mirror) {
            if (!closed) emulator.dispatchKey(if (ctrl) MODIFIER_CTRL else NO_MODIFIERS, key.emulatorKey)
        }
    }

    /** Pastes [text] the way the running program asked for it — bracketed, when it set that mode. */
    fun paste(text: String) {
        synchronized(mirror) {
            if (!closed) emulator.pasteText(text)
        }
    }

    /** Frees the emulator. Output and keys that arrive afterwards are dropped. */
    fun close() {
        synchronized(mirror) {
            if (closed) return
            closed = true
            emulator.close()
        }
    }

    private companion object {
        const val NO_MODIFIERS = 0

        // libvterm's modifier bit for Ctrl, as dispatchKey takes it.
        const val MODIFIER_CTRL = 4

        // How far back a drag can scroll. The library's own default is 1000 lines.
        const val SCROLLBACK_LINES = 10_000
    }
}
