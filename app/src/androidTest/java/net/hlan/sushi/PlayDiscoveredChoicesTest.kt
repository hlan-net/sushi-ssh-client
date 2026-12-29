package net.hlan.sushi

import android.content.Context
import android.widget.AutoCompleteTextView
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.textfield.TextInputLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Discovered choices for a Play parameter: the JSON field, the per-host memory, and the picker
 * field filled from a backend that answers with fixed lines.
 *
 * Instrumented because `PlayParameters` uses `org.json`, which is a stub on the JVM, and the
 * field is a Material view. The views are driven directly on the main thread, not through
 * Espresso, so this also runs on the CI emulator.
 */
@RunWith(AndroidJUnit4::class)
class PlayDiscoveredChoicesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val memory = PlayChoiceMemory(context)
    private val play = Play(name = "choices-test-play", description = "", scriptTemplate = "cd {{ dir }}")
    private val directory = PlayParameter("dir", "Directory", choicesCommand = "find ~ -name CLAUDE.md")
    private val host = SshConnectionConfig(
        id = "choices-test-host",
        alias = "choices-test",
        host = "choices-test.local",
        port = 22,
        username = "pi",
        password = ""
    )

    @Before
    @After
    fun clearMemory() {
        context.getSharedPreferences("play_choice_memory", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Answers every exec with [output]; nothing else is used by the picker. */
    private class FixedOutputBackend(
        private val output: String,
        private val succeeds: Boolean = true
    ) : TerminalBackend {
        override fun connect(onLine: (String) -> Unit, streamMode: Boolean, onConnectionClosed: (() -> Unit)?) =
            SshConnectResult(true, "connected")
        override fun isConnected() = true
        override fun sendText(text: String) = SshCommandResult(true, null, "")
        override fun sendCommand(command: String) = SshCommandResult(true, null, "")
        override fun sendCtrlC() = Unit
        override fun sendCtrlD() = Unit
        override fun resizePty(col: Int, row: Int, widthPx: Int, heightPx: Int) = Unit
        override fun disconnect() = Unit
        override fun execCommand(command: String, timeoutMs: Long, onChunk: ((String) -> Unit)?) =
            SshCommandResult(succeeds, if (succeeds) 0 else 1, output)
    }

    @Test
    fun parameterJson_roundTripsTheChoicesCommand() {
        val decoded = PlayParameters.decode(PlayParameters.encode(listOf(directory))).single()

        assertEquals(directory, decoded)
    }

    @Test
    fun parameterJson_writtenBeforeTheFieldExisted_decodesWithNoChoicesCommand() {
        val json = """[{"key":"dir","label":"Directory","required":true,"secret":false}]"""
        val decoded = PlayParameters.decode(json)

        assertNull(decoded.single().choicesCommand)
        assertEquals("dir", decoded.single().key)
    }

    @Test
    fun memory_remembersPerHost_andOnlyParametersWithChoices() {
        val plain = PlayParameter("name", "Name")
        val secret = PlayParameter("token", "Token", secret = true, choicesCommand = "cat tokens")
        val parameters = listOf(directory, plain, secret)

        val values = mapOf("dir" to " /home/me/src ", "name" to "x", "token" to "s3cret")
        memory.remember(host.id, play, parameters, values)

        assertEquals("/home/me/src", memory.lastUsed(host.id, play, directory))
        assertNull(memory.lastUsed("another-host", play, directory))
        assertNull(memory.lastUsed(host.id, play, plain))
        assertNull(memory.lastUsed(host.id, play, secret))
    }

    @Test
    fun memory_keepsTheOldValue_whenTheNewOneIsBlank() {
        memory.remember(host.id, play, listOf(directory), mapOf("dir" to "/home/me/src"))
        memory.remember(host.id, play, listOf(directory), mapOf("dir" to "  "))

        assertEquals("/home/me/src", memory.lastUsed(host.id, play, directory))
    }

    @Test
    fun parameter_offersChoices_onlyWithACommand_andNeverWhenSecret() {
        assertTrue(directory.offersChoices)
        assertFalse(PlayParameter("name", "Name").offersChoices)
        assertFalse(PlayParameter("name", "Name", choicesCommand = "  ").offersChoices)
        assertFalse(PlayParameter("token", "Token", secret = true, choicesCommand = "cat tokens").offersChoices)
    }

    /** The dropdown's items and the helper text once the field has left its searching state. */
    private fun choicesShownFor(
        backend: TerminalBackend?,
        description: String? = null
    ): Pair<List<String>, String> {
        var layout: TextInputLayout? = null
        var input: EditText? = null
        ActivityScenario.launch(PlaysActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val field = PlayChoiceField(activity, memory) { backend }
                layout = TextInputLayout(activity).also {
                    it.helperText = description
                    input = field.attach(it, play, directory, host)
                }
            }
            // The discovery runs on an IO thread and lands back on the main thread.
            val searching = context.getString(R.string.play_choices_searching, HOST_LABEL)
            var helper = ""
            val deadline = System.currentTimeMillis() + LOAD_TIMEOUT_MS
            do {
                Thread.sleep(POLL_MS)
                scenario.onActivity { helper = layout?.helperText?.toString().orEmpty() }
            } while (helper == searching && System.currentTimeMillis() < deadline)

            var choices = emptyList<String>()
            scenario.onActivity {
                val adapter = (input as AutoCompleteTextView).adapter ?: return@onActivity
                choices = (0 until adapter.count).map { adapter.getItem(it).toString() }
            }
            return choices to helper
        }
    }

    @Test
    fun picker_offersTheBackendsLines_lastUsedFirst() {
        memory.remember(host.id, play, listOf(directory), mapOf("dir" to "/home/me/b"))

        val (choices, helper) = choicesShownFor(FixedOutputBackend("/home/me/a\n/home/me/b\n/home/me/c\n"))

        assertEquals(listOf("/home/me/b", "/home/me/a", "/home/me/c"), choices)
        assertEquals(context.getString(R.string.play_choices_pick_or_type), helper)
    }

    @Test
    fun picker_onceChoicesAreFound_showsTheParametersDescriptionAgain() {
        val (_, helper) = choicesShownFor(FixedOutputBackend("/home/me/a\n"), description = "Where the agent starts")

        assertEquals("Where the agent starts", helper)
    }

    @Test
    fun picker_whenTheCommandFindsNothing_saysSo() {
        val (choices, helper) = choicesShownFor(FixedOutputBackend(""), description = "Where the agent starts")

        assertTrue(choices.isEmpty())
        assertEquals(context.getString(R.string.play_choices_none, HOST_LABEL), helper)
    }

    @Test
    fun picker_whenTheCommandFails_saysSo_andOffersOnlyTheLastUsedValue_notTheErrorText() {
        memory.remember(host.id, play, listOf(directory), mapOf("dir" to "/home/me/b"))

        val (choices, helper) = choicesShownFor(FixedOutputBackend("sh: find: not found", succeeds = false))

        assertEquals(listOf("/home/me/b"), choices)
        assertEquals(context.getString(R.string.play_choices_failed, HOST_LABEL), helper)
    }

    @Test
    fun picker_withoutABackend_asksForATerminalSession_andStillOffersTheLastUsedValue() {
        memory.remember(host.id, play, listOf(directory), mapOf("dir" to "/home/me/b"))

        val (choices, helper) = choicesShownFor(backend = null)

        assertEquals(listOf("/home/me/b"), choices)
        assertEquals(context.getString(R.string.play_choices_needs_terminal, HOST_LABEL), helper)
    }

    private companion object {
        const val HOST_LABEL = "choices-test"
        const val LOAD_TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
