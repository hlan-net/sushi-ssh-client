package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests that line breaks in text committed by a keyboard survive as Enter.
 *
 * They used to be removed whenever they came with other characters, so a command pasted from
 * the keyboard's clipboard lost the Enter that would run it and two lines ran together.
 */
class CommittedTextTest {

    @Test
    fun plainText_isLeftAlone() {
        assertEquals("ls -la", CommittedText.toShellInput("ls -la"))
    }

    @Test
    fun aLoneLineBreak_isEnter() {
        assertEquals("\r", CommittedText.toShellInput("\n"))
        assertEquals("\r", CommittedText.toShellInput("\r"))
        assertEquals("\r", CommittedText.toShellInput("\r\n"))
    }

    @Test
    fun aTrailingLineBreak_isKeptAsEnter() {
        assertEquals("ls\r", CommittedText.toShellInput("ls\n"))
    }

    @Test
    fun lineBreaksBetweenLines_areKeptAsEnter() {
        assertEquals("a\rb\rc", CommittedText.toShellInput("a\nb\nc"))
    }

    /** CRLF is one line break, not two: a Windows-style paste must not add blank lines. */
    @Test
    fun crlf_isOneEnter() {
        assertEquals("a\rb\r", CommittedText.toShellInput("a\r\nb\r\n"))
    }

    @Test
    fun blankLines_areKept() {
        assertEquals("a\r\rb", CommittedText.toShellInput("a\n\nb"))
    }
}
