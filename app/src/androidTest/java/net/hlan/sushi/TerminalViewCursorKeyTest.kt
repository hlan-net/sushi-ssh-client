package net.hlan.sushi

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests for the cursor keys reaching the shell.
 *
 * Before this, [TerminalView]'s input connection handled Enter, Tab and Backspace and dropped
 * everything else, and nothing in the app ever emitted an ANSI cursor sequence — so command
 * history was unreachable however it was pressed, from the on-screen row or a hardware keyboard.
 */
@RunWith(AndroidJUnit4::class)
class TerminalViewCursorKeyTest {

    private lateinit var view: TerminalView
    private val sent = mutableListOf<String>()

    @Before
    fun setUp() {
        view = TerminalView(InstrumentationRegistry.getInstrumentation().targetContext)
        view.onInputText = { sent += it }
    }

    private fun pressKey(keyCode: Int) {
        val connection = view.onCreateInputConnection(EditorInfo())
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    }

    /**
     * The sequences xterm sends with the cursor keypad in normal mode. Pinned because a typo
     * would reach the shell as printable junk rather than failing anywhere visible.
     */
    @Test
    fun cursorSequences_areTheNormalModeXtermOnes() {
        assertEquals("[A", TerminalView.CURSOR_UP)
        assertEquals("[B", TerminalView.CURSOR_DOWN)
    }

    @Test
    fun dpadUp_sendsCursorUp() {
        pressKey(KeyEvent.KEYCODE_DPAD_UP)

        assertEquals(listOf("[A"), sent)
    }

    @Test
    fun dpadDown_sendsCursorDown() {
        pressKey(KeyEvent.KEYCODE_DPAD_DOWN)

        assertEquals(listOf("[B"), sent)
    }

    /** Key-up must not double the keystroke: the connection only acts on ACTION_DOWN. */
    @Test
    fun keyUpEvent_sendsNothing() {
        val connection = view.onCreateInputConnection(EditorInfo())
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP))

        assertTrue(sent.isEmpty())
    }

    /**
     * Enter is CR, as every terminal sends it. LF is Ctrl+J, which a raw-mode program such as an
     * agent's prompt box reads as "insert a newline" instead of "submit".
     */
    @Test
    fun enterTabAndBackspace_sendTheirControlBytes() {
        pressKey(KeyEvent.KEYCODE_ENTER)
        pressKey(KeyEvent.KEYCODE_TAB)
        pressKey(KeyEvent.KEYCODE_DEL)

        assertEquals(listOf("\r", "\t", "\b"), sent)
    }

    /** Soft keyboards may commit Enter as text instead of sending a key event. */
    @Test
    fun committedNewline_sendsCarriageReturn() {
        val connection = view.onCreateInputConnection(EditorInfo())
        connection.commitText("\n", 1)
        connection.commitText("\r", 1)
        connection.commitText("\r\n", 1)

        assertEquals(listOf("\r", "\r", "\r"), sent)
    }

    /**
     * A keyboard's clipboard strip commits several lines in one call. The line breaks used to be
     * removed, so the pasted command had no Enter to run it; each is one Enter now.
     */
    @Test
    fun committedTextWithLineBreaks_keepsThemAsCarriageReturns() {
        val connection = view.onCreateInputConnection(EditorInfo())
        connection.commitText("ls\n", 1)
        connection.commitText("a\r\nb", 1)

        assertEquals(listOf("ls\r", "a\rb"), sent)
    }

    /** The keypad's Enter is a key code of its own; it goes through both paths like the main one. */
    @Test
    fun numpadEnter_sendsCarriageReturn() {
        pressKey(KeyEvent.KEYCODE_NUMPAD_ENTER)
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_ENTER))

        assertEquals(listOf("\r", "\r"), sent)
    }

    // --- the path a physical keyboard actually takes ---

    /**
     * A hardware key is dispatched to the focused view, not through the input connection, and
     * this view is a selectable text view with a movement method — both of which answer the
     * arrows themselves. Dispatching for real is the only way to see that the terminal claims
     * the key first.
     */
    @Test
    fun dispatchedArrowKeys_reachTheShell() {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))

        assertEquals(listOf("\u001B[A", "\u001B[B"), sent)
    }

    @Test
    fun dispatchedEnterTabAndBackspace_reachTheShell() {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))

        assertEquals(listOf("\r", "\t", "\b"), sent)
    }

    /**
     * With no shell attached the view is just a log, so the arrows must fall through to the
     * movement method and scroll it rather than being swallowed.
     */
    @Test
    fun withoutAShell_arrowKeysAreLeftToTheTextView() {
        view.onInputText = null

        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))

        assertTrue(sent.isEmpty())
    }

    /**
     * Left and right are deliberately still dropped. The shell would handle them, but
     * [TerminalView] is a line buffer with no cursor of its own, so a mid-line edit would send
     * the right command while drawing the wrong line. They come with cursor emulation.
     */
    @Test
    fun horizontalArrows_areNotSentYet() {
        pressKey(KeyEvent.KEYCODE_DPAD_LEFT)
        pressKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))

        assertTrue(sent.isEmpty())
    }
}
