package net.hlan.sushi.terminal

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.hlan.sushi.HostKind
import net.hlan.sushi.LocalShellBackend
import net.hlan.sushi.R
import net.hlan.sushi.RuntimePermissions
import net.hlan.sushi.SshSettings
import net.hlan.sushi.TerminalActivity
import net.hlan.sushi.TerminalSessionHolder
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

    /**
     * A key of the row goes through the emulator's key encoder and reaches the program: the
     * shell reads three bytes with the terminal in raw mode, and Up is `ESC [ A`, or `ESC O A`
     * when the program has asked for application cursor keys.
     */
    @Test
    fun keyRowArrow_reachesTheProgramAsItsEscapeSequence() {
        launchOnLocalShell()

        val script = File(context.cacheDir, "emulator-terminal-test.sh")
        script.writeText(
            """
            stty -icanon -echo min 1 time 0
            IFS= read -r -N 3 key
            stty icanon echo
            printf '%s' "${'$'}key" | od -An -tx1 > '${answerFile.path}'
            """.trimIndent() + "\n"
        )
        type("sh '${script.path}'\r")
        Thread.sleep(SETTLE_MS)

        click(context.getString(R.string.terminal_key_up_desc))

        val bytes = awaitAnswer().trim().split(Regex("\\s+"))
        assertTrue("got $bytes", bytes == listOf("1b", "5b", "41") || bytes == listOf("1b", "4f", "41"))
    }

    /** The new screen replaces the old status text, connect button and key rows; it does not add to them. */
    @Test
    fun newScreen_showsItsBarAndHidesTheOldControls() {
        launchOnLocalShell()

        waitFor({ "The status bar does not offer End: ${screenLabels()}" }) {
            findOnScreen(context.getString(R.string.terminal_bar_end)) != null
        }
        scenario!!.onActivity { activity ->
            listOf(
                R.id.terminal_status_text,
                R.id.terminal_connect_button,
                R.id.terminal_output_text,
                R.id.terminal_enter_button
            ).forEach { id ->
                assertTrue("view $id is still shown", !activity.findViewById<View>(id).isShown)
            }
        }
    }

    /** Nothing of the screen sits under the status bar or the navigation bar. */
    @Test
    fun newScreen_staysClearOfTheSystemBars() {
        launchOnLocalShell()

        waitFor("The screen is still under a system bar") {
            var clear = false
            scenario!!.onActivity { activity ->
                val bar = activity.findViewById<View>(R.id.terminal_emulator_bar)
                val screen = activity.findViewById<View>(R.id.terminal_emulator_view)
                val bars = ViewCompat.getRootWindowInsets(bar)
                    ?.getInsets(WindowInsetsCompat.Type.systemBars())
                if (bars != null && bar.isLaidOut && screen.isLaidOut) {
                    val position = IntArray(2)
                    bar.getLocationInWindow(position)
                    val top = position[1]
                    screen.getLocationInWindow(position)
                    val bottom = position[1] + screen.height
                    clear = top >= bars.top && bottom <= bar.rootView.height - bars.bottom
                }
            }
            clear
        }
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
        waitFor("Local shell did not connect") { TerminalSessionHolder.isConnected() }
        // The grid is laid out, and the PTY told its size, shortly after the connect.
        Thread.sleep(SETTLE_MS)
    }

    /** Types into the session through the same ordered queue the keyboard's text goes through. */
    private fun type(input: String) {
        val backend = TerminalSessionHolder.getActiveBackend() ?: throw AssertionError("No session to type into")
        assertTrue("The session refused: $input", backend.sendText(input).success)
    }

    /**
     * Clicks what a screen reader would find under [label]. The emulator redraws on a frame loop
     * of its own, which a Compose test rule would wait on for ever, so the screen is driven the
     * way an accessibility service drives it.
     */
    private fun click(label: String) {
        waitFor({ "Nothing on screen is labelled \"$label\": ${screenLabels()}" }) { findOnScreen(label) != null }
        val node = findOnScreen(label) ?: throw AssertionError("\"$label\" went away")
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        assertTrue(
            "\"$label\" is not clickable",
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        )
    }

    private fun findOnScreen(label: String): AccessibilityNodeInfo? {
        dismissCompatibilityDialog()
        return screenNodes().firstOrNull { it.matches(label) }
    }

    private fun AccessibilityNodeInfo.matches(label: String): Boolean =
        text?.toString() == label || contentDescription?.toString() == label

    /**
     * On an image with 16 KB pages the system puts an "Android App Compatibility" dialog over a
     * debuggable app whose native libraries are not aligned for it, and the app's own window is
     * not readable while it is up.
     */
    private fun dismissCompatibilityDialog() {
        val nodes = screenNodes()
        if (nodes.none { it.matches(COMPATIBILITY_DIALOG_TITLE) }) return
        nodes.firstOrNull { it.matches("OK") }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(POLL_MS)
    }

    /**
     * Every node of every window, walked by hand: a search by text skips virtual nodes.
     */
    private fun screenNodes(): List<AccessibilityNodeInfo> {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val found = mutableListOf<AccessibilityNodeInfo>()
        val pending = ArrayDeque(automation.windows.mapNotNull { it.root })
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            found += node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { pending += it }
            }
        }
        return found
    }

    private fun screenLabels(): String =
        screenNodes().mapNotNull { (it.text ?: it.contentDescription)?.toString() }.toString()

    private fun awaitAnswer(): String {
        waitFor("The shell wrote no answer to ${answerFile.name}") {
            answerFile.exists() && answerFile.length() > 0
        }
        return answerFile.readText()
    }

    private fun waitFor(message: String, condition: () -> Boolean) = waitFor({ message }, condition)

    private fun waitFor(message: () -> String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(POLL_MS)
        }
        throw AssertionError(message())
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
        const val COMPATIBILITY_DIALOG_TITLE = "Android App Compatibility"
    }
}
