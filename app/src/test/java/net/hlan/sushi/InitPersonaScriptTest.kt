package net.hlan.sushi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Runs [ManagedPlays.buildInitPersonaScript] in a real `sh` against a temporary home. */
class InitPersonaScriptTest {

    @get:Rule
    val home = TemporaryFolder()

    private val persona get() = File(home.root, ".config/sushi/SUSHI.md")
    private val config get() = File(home.root, ".config/sushi/config.conf")

    @Before
    fun needsAShell() {
        assumeTrue("needs /bin/sh", File("/bin/sh").canExecute())
    }

    private fun runScript(overwrite: Boolean = false): String {
        val process = ProcessBuilder("/bin/sh", "-c", ManagedPlays.buildInitPersonaScript(overwrite))
            .apply { environment()["HOME"] = home.root.path }
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        return output
    }

    private fun existingPersona(text: String) {
        persona.parentFile!!.mkdirs()
        persona.writeText(text)
    }

    @Test
    fun freshHome_getsAPersonaWithTheSystemDetailsFilledIn() {
        val output = runScript()

        val text = persona.readText()
        assertTrue(output, "initialized" in output)
        assertTrue(text, Regex("""- \*\*Hostname\*\*: [^$\s]+""").containsMatchIn(text))
        assertTrue(text, Regex("""- \*\*Hardware\*\*: \S+""").containsMatchIn(text))
        assertTrue(text, "- **User Home**: ${home.root.path}\n" in text)
        assertFalse(text, '$' in text)
        assertFalse(text, '\\' in text)
        assertTrue(text, "\n```bash\nuptime -p" in text)
        assertTrue(File(home.root, ".config/sushi/scripts/profile_system.sh").canExecute())
        assertTrue(File(home.root, ".config/sushi/knowledge").isDirectory)
        assertTrue(config.exists())
    }

    @Test
    fun existingPersonaAndConfig_areKept() {
        existingPersona("# Mine\n- **Hostname**: ekho\ncosts \$HW\n")
        config.writeText("log_dir = /srv/logs\n")

        val output = runScript()

        assertTrue(output, "kept" in output)
        assertEquals("# Mine\n- **Hostname**: ekho\ncosts \$HW\n", persona.readText())
        assertEquals("log_dir = /srv/logs\n", config.readText())
    }

    @Test
    fun personaWithLiteralPlaceholders_isFilledIn_andTheUsersEditsStay() {
        existingPersona(
            "- **Hostname**: \$(hostname)\n- **Hardware**: \$HW\n- **User Home**: \$HOME\n" +
                "\\`\\`\\`bash\nuptime\n\\`\\`\\`\nMy own line with \$HOME and a \\` in it\n" +
                "- Initialized: \$(date '+%Y-%m-%d %H:%M:%S')\n"
        )

        runScript()

        val lines = persona.readText().lines()
        assertFalse(lines[0], '$' in lines[0])
        assertFalse(lines[1], '$' in lines[1])
        assertEquals("- **User Home**: ${home.root.path}", lines[2])
        assertEquals(listOf("```bash", "uptime", "```"), lines.subList(3, 6))
        assertEquals("My own line with \$HOME and a \\` in it", lines[6])
        assertTrue(lines[7], Regex("""- Initialized: \d{4}-\d\d-\d\d .*""").matches(lines[7]))
        assertEquals(listOf("SUSHI.md"), persona.parentFile!!.list()!!.filter { "SUSHI.md" in it })
    }

    @Test
    fun reset_replacesThePersona_butKeepsTheConfig() {
        existingPersona("# Mine\n")
        config.writeText("log_dir = /srv/logs\n")

        runScript(overwrite = true)

        assertTrue(persona.readText().startsWith("# Sushi AI Persona Configuration"))
        assertEquals("log_dir = /srv/logs\n", config.readText())
    }
}
