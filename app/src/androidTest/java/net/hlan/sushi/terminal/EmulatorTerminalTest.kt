package net.hlan.sushi.terminal

import android.content.Intent
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.hlan.sushi.HostKind
import net.hlan.sushi.LocalShellBackend
import net.hlan.sushi.R
import net.hlan.sushi.RuntimePermissions
import net.hlan.sushi.SshSettings
import net.hlan.sushi.TerminalActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The terminal on the emulator, end to end on the local shell: the real PTY, the real activity
 * and the minified build, so a native library or a class R8 stripped fails here.
 *
 * The emulator's grid is not readable from a test, so each test has the shell ask the terminal
 * something only a real emulator can answer and write the answer to a file.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorTerminalTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val answerFile get() = File(context.cacheDir, "emulator-terminal-test.txt")
    private var scenario: ActivityScenario<TerminalActivity>? = null

    @Before
    fun setUp() {
        RuntimePermissions.grantAll()
        answerFile.delete()
        assumePtyAvailable()
    }

    @After
    fun tearDown() {
        scenario?.close()
        answerFile.delete()
    }

    /**
     * `ESC [ 5 ; 10 H` moves the cursor and `ESC [ 6 n` asks where it is. The line-buffer
     * terminal drops both. An emulator moves, and answers `ESC [ 5 ; 10 R` as input — which the
     * shell reads here, so the test also covers the way back: emulator to session, in order.
     */
    @Test
    fun cursorAddressing_isHonouredAndReportedBackToTheProgram() {
        launchOnLocalShell()

        // Raw mode for the read: a canonical-mode PTY hands a line over only at a newline, and
        // the terminal's answer has none.
        val script = File(context.cacheDir, "emulator-terminal-test.sh")
        script.writeText(
            """
            stty -icanon -echo min 1 time 0
            printf '\033[5;10H\033[6n'
            IFS= read -r -d R pos
            stty icanon echo
            printf '%s' "${'$'}{pos#*\[}" > '${answerFile.path}'
            """.trimIndent() + "\n"
        )

        type("sh '${script.path}'\r")

        assertEquals("5;10", awaitAnswer())
    }

    /** The PTY is told the size of the grid the screen laid out, not left at a default. */
    @Test
    fun ptySize_followsTheGridOnScreen() {
        launchOnLocalShell()

        type("stty size > '${answerFile.path}'\r")

        val (rows, columns) = awaitAnswer().trim().split(" ").map { it.toInt() }
        assertTrue("rows=$rows", rows in 5..200)
        assertTrue("columns=$columns", columns in 20..400)
        // 24 x 80 is what an emulator starts at before any layout; a phone's screen is neither.
        assertTrue("PTY still at the 24x80 default", rows != 24 || columns != 80)
    }

    /** The key row's Enter goes through the emulator's key encoder and still submits a line. */
    @Test
    fun keyRowEnter_submitsTheTypedLine() {
        launchOnLocalShell()

        type("printf ok > '${answerFile.path}'")
        scenario!!.onActivity { it.findViewById<android.view.View>(R.id.terminal_enter_button).performClick() }

        assertEquals("ok", awaitAnswer())
    }

    private fun launchOnLocalShell() {
        val settings = SshSettings(context)
        settings.seedLocalHostIfMissing()
        val localHost = settings.getHosts().first { it.kind == HostKind.LOCAL }
        // Extra names as literals: the constants are private to the activity, and the minified
        // build keeps no test-only accessor for them.
        val intent = Intent(context, TerminalActivity::class.java)
            .putExtra("extra_auto_connect", true)
            .putExtra("extra_host_id", localHost.id)
            .putExtra("extra_terminal_emulator", true)
        scenario = ActivityScenario.launch(intent)
        waitFor("Local shell did not connect") {
            var connected = false
            scenario!!.onActivity { activity ->
                val status = activity.findViewById<TextView>(R.id.terminal_status_text).text.toString()
                connected = status == activity.getString(R.string.terminal_status_connected)
            }
            connected
        }
        // The grid is laid out, and the PTY told its size, shortly after the connect.
        Thread.sleep(SETTLE_MS)
    }

    /** Types into the session the way the soft keyboard's text reaches it. */
    private fun type(input: String) {
        scenario!!.onActivity { activity ->
            val sendRaw = TerminalActivity::class.java.getDeclaredMethod("sendRaw", String::class.java)
            sendRaw.isAccessible = true
            sendRaw.invoke(activity, input)
        }
    }

    private fun awaitAnswer(): String {
        waitFor("The shell wrote no answer to ${answerFile.name}") {
            answerFile.exists() && answerFile.length() > 0
        }
        return answerFile.readText()
    }

    private fun waitFor(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(POLL_MS)
        }
        throw AssertionError(message)
    }

    private fun assumePtyAvailable() {
        val probe = LocalShellBackend(context)
        val result = probe.connect(onLine = {}, streamMode = true)
        probe.disconnect()
        Assume.assumeTrue("No PTY on this target: ${result.message}", result.success)
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val POLL_MS = 100L
        const val SETTLE_MS = 1_000L
    }
}
