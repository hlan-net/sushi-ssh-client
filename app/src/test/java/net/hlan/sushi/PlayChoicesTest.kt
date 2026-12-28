package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What [PlayChoices] makes of a discovery command's output, and what it does when it fails. */
class PlayChoicesTest {

    private val command = "find ~ -name CLAUDE.md"

    @Test
    fun parse_takesOneChoicePerNonBlankLine_trimmed_inTheCommandsOrder() {
        val output = "/home/me/src/sushi\n\n  /home/me/notes  \r\n/home/me/src/homelab\n"

        assertEquals(
            listOf("/home/me/src/sushi", "/home/me/notes", "/home/me/src/homelab"),
            PlayChoices.parse(output, lastUsed = null)
        )
    }

    @Test
    fun parse_dropsRepeats() {
        assertEquals(listOf("a", "b"), PlayChoices.parse("a\nb\na\n", lastUsed = null))
    }

    @Test
    fun parse_putsTheLastUsedValueFirst_withoutListingItTwice() {
        assertEquals(listOf("b", "a", "c"), PlayChoices.parse("a\nb\nc", lastUsed = "b"))
    }

    @Test
    fun parse_keepsALastUsedValueTheCommandNoLongerLists() {
        assertEquals(listOf("/typed/by/hand", "a"), PlayChoices.parse("a", lastUsed = " /typed/by/hand "))
    }

    @Test
    fun parse_ignoresABlankLastUsedValue_andEmptyOutput() {
        assertTrue(PlayChoices.parse("", lastUsed = "  ").isEmpty())
        assertTrue(PlayChoices.parse("\n \n", lastUsed = null).isEmpty())
    }

    @Test
    fun parse_stopsAtTheLimit() {
        val output = (1..PlayChoices.MAX_CHOICES + 50).joinToString("\n") { "dir$it" }

        val choices = PlayChoices.parse(output, lastUsed = null)

        assertEquals(PlayChoices.MAX_CHOICES, choices.size)
        assertEquals("dir1", choices.first())
    }

    @Test
    fun load_runsTheCommandOnTheExecChannel_andReturnsItsLines() {
        val backend = FakeTerminalBackend()
        backend.on(command, SshCommandResult(true, 0, "/home/me/a\n/home/me/b\n"))

        val result = PlayChoices.load(backend, command, lastUsed = "/home/me/b")

        assertEquals(listOf(command), backend.executed)
        assertEquals(PlayChoices.Result.Found(listOf("/home/me/b", "/home/me/a")), result)
    }

    @Test
    fun load_commandThatFindsNothing_isFoundWithNoChoices() {
        val backend = FakeTerminalBackend()
        backend.on(command, SshCommandResult(true, 0, ""))

        assertEquals(PlayChoices.Result.Found(emptyList()), PlayChoices.load(backend, command, lastUsed = null))
    }

    @Test
    fun load_failedCommand_isAFailure_withNoneOfItsErrorTextAsChoices() {
        val backend = FakeTerminalBackend()
        backend.on(command, SshCommandResult(false, 127, "sh: find: not found"))

        assertEquals(PlayChoices.Result.Failed, PlayChoices.load(backend, command, lastUsed = "/home/me/b"))
    }

    @Test
    fun lastUsedOnly_isTheTrimmedValue_orNothing() {
        assertEquals(listOf("/home/me/b"), PlayChoices.lastUsedOnly(" /home/me/b "))
        assertTrue(PlayChoices.lastUsedOnly("  ").isEmpty())
        assertTrue(PlayChoices.lastUsedOnly(null).isEmpty())
    }

    @Test
    fun load_backendThatThrows_isAFailure_notACrash() {
        val backend = FakeTerminalBackend()
        backend.beforeExecute = { error("channel closed") }

        assertEquals(PlayChoices.Result.Failed, PlayChoices.load(backend, command, lastUsed = null))
    }
}
