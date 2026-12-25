package net.hlan.sushi

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The host editor's Startup command field loads what the host has and saves what the field holds.
 *
 * Drives the views directly on the main thread instead of through Espresso, so it needs no window
 * focus and runs on the CI emulator as well as on a device.
 */
@RunWith(AndroidJUnit4::class)
class HostEditStartupCommandTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sshSettings = SshSettings(context)

    @Before
    fun saveHost() {
        sshSettings.saveHost(host("echo ready"))
    }

    @After
    fun deleteHost() {
        sshSettings.deleteHost(HOST_ID)
    }

    private fun host(startupCommand: String?) = SshConnectionConfig(
        id = HOST_ID,
        alias = "startup-command-test",
        host = "startup-command-test.local",
        port = 22,
        username = "pi",
        password = "",
        startupCommand = startupCommand
    )

    private fun savedStartupCommand(): String? =
        sshSettings.getHosts().single { it.id == HOST_ID }.startupCommand

    /** Opens the editor on the test host, hands the field to [edit], then presses Save. */
    private fun editAndSave(edit: (TextView) -> Unit) {
        val intent = Intent(context, HostEditActivity::class.java)
            .putExtra(HostEditActivity.EXTRA_HOST_ID, HOST_ID)
        ActivityScenario.launch<HostEditActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                edit(activity.findViewById(R.id.startup_command_input))
                activity.findViewById<View>(R.id.save_button).performClick()
            }
        }
    }

    @Test
    fun editor_showsTheSavedCommand_andSavingKeepsIt() {
        editAndSave { field -> assertEquals("echo ready", field.text.toString()) }

        assertEquals("echo ready", savedStartupCommand())
    }

    @Test
    fun editor_savesAChangedCommandTrimmed() {
        editAndSave { field -> field.text = "  tmux attach || tmux new  " }

        assertEquals("tmux attach || tmux new", savedStartupCommand())
    }

    @Test
    fun editor_savesAnEmptiedFieldAsNoCommand() {
        editAndSave { field -> field.text = "   " }

        assertNull(savedStartupCommand())
    }

    private companion object {
        const val HOST_ID = "startup-command-test-host"
    }
}
