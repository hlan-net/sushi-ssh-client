package net.hlan.sushi

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [TerminalSessionHolder] is a plain Kotlin object with no Android dependency — these ran as
 * part of the instrumented `AiConversationTest` for no reason beyond history; moved here on
 * v0.9.0's Compose port so they run on the JVM like the rest of this package's tests.
 */
class TerminalSessionHolderTest {

    private val config = SshConnectionConfig(host = "ekho.local", port = 22, username = "pi", password = "")
    private val backend = FakeTerminalBackend()

    @Before
    fun setUp() {
        TerminalSessionHolder.clearActiveConnection()
    }

    @After
    fun tearDown() {
        TerminalSessionHolder.clearActiveConnection()
    }

    @Test
    fun initialState_isNotConnected() {
        assertFalse(TerminalSessionHolder.isConnected())
        assertNull(TerminalSessionHolder.getActiveSshClient())
        assertNull(TerminalSessionHolder.getActiveConfig())
        assertNull(TerminalSessionHolder.getActiveBackend())
    }

    @Test
    fun setActiveConnection_reportsConnectedWithTheGivenBackendAndConfig() {
        TerminalSessionHolder.setActiveConnection(backend, config)

        assertTrue(TerminalSessionHolder.isConnected())
        assertEquals(backend, TerminalSessionHolder.getActiveBackend())
        assertEquals(config, TerminalSessionHolder.getActiveConfig())
        // FakeTerminalBackend is not an SshClient, so the typed accessor stays null — only
        // TerminalSessionHolderConnection/getActiveBackend see it through the interface.
        assertNull(TerminalSessionHolder.getActiveSshClient())
    }

    @Test
    fun setActiveConnection_replacesBackendAndConfigTogether() {
        val otherBackend = FakeTerminalBackend()
        val otherConfig = config.copy(id = "other-host-id", host = "other.local")
        TerminalSessionHolder.setActiveConnection(backend, config)

        TerminalSessionHolder.setActiveConnection(otherBackend, otherConfig)

        assertEquals(otherBackend, TerminalSessionHolder.getActiveBackend())
        assertEquals(otherConfig, TerminalSessionHolder.getActiveConfig())
        assertNull(TerminalSessionHolder.getActiveSshClient())
    }

    @Test
    fun clearActiveConnection_returnsToNotConnected() {
        TerminalSessionHolder.setActiveConnection(backend, config)

        TerminalSessionHolder.clearActiveConnection()

        assertFalse(TerminalSessionHolder.isConnected())
        assertNull(TerminalSessionHolder.getActiveSshClient())
        assertNull(TerminalSessionHolder.getActiveConfig())
        assertNull(TerminalSessionHolder.getActiveBackend())
    }

    @Test
    fun listeners_areNotifiedOnConnectAndDisconnect() {
        var connectedCount = 0
        var disconnectedCount = 0
        val listener = object : TerminalSessionHolder.ConnectionListener {
            override fun onConnected() { connectedCount++ }
            override fun onDisconnected() { disconnectedCount++ }
        }
        TerminalSessionHolder.addListener(listener)

        TerminalSessionHolder.setActiveConnection(backend, config)
        TerminalSessionHolder.clearActiveConnection()

        assertEquals(1, connectedCount)
        assertEquals(1, disconnectedCount)

        TerminalSessionHolder.removeListener(listener)
        TerminalSessionHolder.setActiveConnection(backend, config)
        assertEquals("a removed listener must not be notified again", 1, connectedCount)
    }

    @Test
    fun listener_mayRemoveItselfFromInsideACallback() {
        var laterListenerNotified = false
        val oneShot = object : TerminalSessionHolder.ConnectionListener {
            override fun onConnected() { TerminalSessionHolder.removeListener(this) }
            override fun onDisconnected() = Unit
        }
        val later = object : TerminalSessionHolder.ConnectionListener {
            override fun onConnected() { laterListenerNotified = true }
            override fun onDisconnected() = Unit
        }
        TerminalSessionHolder.addListener(oneShot)
        TerminalSessionHolder.addListener(later)

        try {
            // A plain list threw ConcurrentModificationException here.
            TerminalSessionHolder.setActiveConnection(backend, config)

            assertTrue("listeners after the removed one still hear the event", laterListenerNotified)
        } finally {
            TerminalSessionHolder.removeListener(oneShot)
            TerminalSessionHolder.removeListener(later)
        }
    }

    // --- expectDisconnect / consumeExpectedDisconnect (ROADMAP.md v0.9.x: Reboot Host) ---

    @Test
    fun expectDisconnect_armsForTheActiveHost_andIsConsumedOnce() {
        TerminalSessionHolder.setActiveConnection(backend, config)

        assertTrue(TerminalSessionHolder.expectDisconnect(config.id))

        assertTrue(TerminalSessionHolder.consumeExpectedDisconnect(config.id))
        assertFalse(
            "consuming again must not report a second expected disconnect",
            TerminalSessionHolder.consumeExpectedDisconnect(config.id)
        )
    }

    @Test
    fun expectDisconnect_doesNotArmForAHostWithNoActiveSession() {
        // Rebooting host B while the terminal is on host A: nothing here will disconnect, and a
        // pending mark for B would mislabel some later, unrelated disconnect of B.
        val otherHost = config.copy(id = "other-host-id", host = "other.local")
        TerminalSessionHolder.setActiveConnection(backend, config)

        assertFalse(TerminalSessionHolder.expectDisconnect(otherHost.id))

        TerminalSessionHolder.clearActiveConnection()
        TerminalSessionHolder.setActiveConnection(backend, otherHost)
        assertFalse(TerminalSessionHolder.consumeExpectedDisconnect(otherHost.id))
    }

    @Test
    fun expectDisconnect_doesNotArmWithNoSessionAtAll() {
        assertFalse(TerminalSessionHolder.expectDisconnect(config.id))
        assertFalse(TerminalSessionHolder.consumeExpectedDisconnect(config.id))
    }

    @Test
    fun cancelExpectedDisconnect_withdrawsIt() {
        // The reboot command never reached the shell, so no disconnect is coming.
        TerminalSessionHolder.setActiveConnection(backend, config)
        TerminalSessionHolder.expectDisconnect(config.id)

        TerminalSessionHolder.cancelExpectedDisconnect(config.id)

        assertFalse(TerminalSessionHolder.consumeExpectedDisconnect(config.id))
    }

    @Test
    fun clearActiveConnection_dropsAPendingExpectation() {
        TerminalSessionHolder.setActiveConnection(backend, config)
        TerminalSessionHolder.expectDisconnect(config.id)

        TerminalSessionHolder.clearActiveConnection()
        TerminalSessionHolder.setActiveConnection(backend, config)

        assertFalse(
            "a session that ended for its own reason must not leave the mark for the next one",
            TerminalSessionHolder.consumeExpectedDisconnect(config.id)
        )
    }

    @Test
    fun connectedBackendFor_returnsTheBackendOnlyForTheActiveHost() {
        TerminalSessionHolder.setActiveConnection(backend, config)

        assertEquals(backend, TerminalSessionHolder.connectedBackendFor(config.id))
        assertNull(TerminalSessionHolder.connectedBackendFor("another-host"))
    }

    @Test
    fun connectedBackendFor_isNullWithoutASessionOrWhenItHasDropped() {
        assertNull(TerminalSessionHolder.connectedBackendFor(config.id))

        val dropped = object : TerminalBackend by backend {
            override fun isConnected() = false
        }
        TerminalSessionHolder.setActiveConnection(dropped, config)

        assertNull(TerminalSessionHolder.connectedBackendFor(config.id))
    }
}
