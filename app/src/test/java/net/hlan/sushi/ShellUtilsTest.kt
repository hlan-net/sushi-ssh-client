package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class ShellUtilsTest {

    @Test fun emptyValue_isAnEmptyQuotedWord() {
        assertEquals("''", ShellUtils.shellQuote(""))
    }

    @Test fun plainValue_isSingleQuoted() {
        assertEquals("'hello world'", ShellUtils.shellQuote("hello world"))
    }

    @Test fun singleQuote_isClosedEscapedAndReopened() {
        assertEquals("'o'\\''brien'", ShellUtils.shellQuote("o'brien"))
    }

    /**
     * The property that matters: whatever the value, a real shell reads the quoted form back as
     * exactly one word with exactly that content — nothing is expanded and nothing is executed.
     */
    @Test fun quotedValue_roundTripsThroughARealShell() {
        assumeTrue("needs /bin/sh", File("/bin/sh").canExecute())

        val values = listOf(
            "plain",
            "",
            "   ",
            "o'brien",
            "'",
            "''",
            "a' ; echo INJECTED ; 'b",
            "\$(echo INJECTED)",
            "`echo INJECTED`",
            "back\\slash \"double\" \$HOME",
            "semi; colon && amp | pipe > redirect",
            "line one\nline two",
            "tab\there * ? [glob]"
        )

        values.forEach { value ->
            assertEquals(
                "round trip of <$value>",
                "[$value]",
                runShell("printf '[%s]' ${ShellUtils.shellQuote(value)}")
            )
        }
    }

    private fun runShell(command: String): String {
        val process = ProcessBuilder("/bin/sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        check(process.waitFor(10, TimeUnit.SECONDS)) { "shell did not finish: $command" }
        return output
    }
}
