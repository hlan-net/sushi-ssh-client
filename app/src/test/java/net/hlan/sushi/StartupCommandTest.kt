package net.hlan.sushi

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The per-host startup command: what counts as "none", and that the field keeps the saved-hosts
 * JSON readable in both directions (the rewrite plan's §4.1 data contract).
 */
class StartupCommandTest {

    // Built the way SshSettings builds its own adapter.
    private val hostListAdapter = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        .adapter<List<SshConnectionConfig>>(
            Types.newParameterizedType(List::class.java, SshConnectionConfig::class.java)
        )

    private fun host(startupCommand: String?) = SshConnectionConfig(
        id = "h1",
        host = "ekho.local",
        port = 22,
        username = "pi",
        password = "",
        startupCommand = startupCommand
    )

    @Test
    fun resolvedStartupCommand_isNullWhenUnsetOrBlank() {
        assertNull(host(null).resolvedStartupCommand())
        assertNull(host("").resolvedStartupCommand())
        assertNull(host("  \t ").resolvedStartupCommand())
    }

    @Test
    fun resolvedStartupCommand_trimsSurroundingWhitespace() {
        assertEquals("tmux attach || tmux new", host("  tmux attach || tmux new \n").resolvedStartupCommand())
    }

    @Test
    fun hostSavedBeforeTheFieldExisted_parsesWithNoStartupCommand() {
        val json = """[{"kind":"SSH","id":"h1","alias":"","host":"ekho.local","port":22,"username":"pi","password":""}]"""

        val parsed = hostListAdapter.fromJson(json).orEmpty().single()

        assertNull(parsed.startupCommand)
        assertNull(parsed.resolvedStartupCommand())
    }

    @Test
    fun startupCommand_roundTripsThroughTheHostsJson() {
        val json = hostListAdapter.toJson(listOf(host("tmux attach || tmux new")))

        assertEquals("tmux attach || tmux new", hostListAdapter.fromJson(json).orEmpty().single().startupCommand)
    }

    @Test
    fun hostWithoutStartupCommand_writesNoField() {
        assertFalse(hostListAdapter.toJson(listOf(host(null))).contains("startupCommand"))
    }
}
