package net.hlan.sushi

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Singleton holder for the active terminal session.
 * Keeps a typed SshClient reference alongside the TerminalBackend so that
 * SSH-only callers (ConversationManager, SettingsActivity) continue to work
 * without being forced onto the interface.
 */
object TerminalSessionHolder {
    /** One connection's backend, typed SSH client and host, published together. */
    private class ActiveSession(
        val backend: TerminalBackend,
        val sshClient: SshClient?,
        val config: SshConnectionConfig,
    )

    // Written on the main thread, read from IO coroutines (ConversationViewModel, a Play's
    // expectDisconnect) and the foreground service. A single volatile reference to an immutable
    // holder, so a reader sees one connection's values or none, never a mix of two.
    @Volatile private var activeSession: ActiveSession? = null

    // Copy-on-write: a listener may add or remove listeners (itself included) from inside a
    // callback, which would throw ConcurrentModificationException on a plain list mid-iteration.
    private val connectionListeners = CopyOnWriteArrayList<ConnectionListener>()

    // Set from a Play's IO coroutine, read on the main thread by TerminalActivity.
    @Volatile
    private var expectedDisconnectHostId: String? = null

    /**
     * [sshClient] is given when [backend] is a wrapper around the client, such as
     * [QueuedTerminalBackend], and so cannot be recognised as one itself.
     */
    fun setActiveConnection(
        backend: TerminalBackend,
        config: SshConnectionConfig,
        sshClient: SshClient? = backend as? SshClient,
    ) {
        activeSession = ActiveSession(backend, sshClient, config)
        notifyConnected()
    }

    fun clearActiveConnection() {
        // An expectation only ever belongs to the active session, so it ends with it — it must not
        // survive to misclassify a later, unrelated disconnect.
        synchronized(expectationLock) {
            expectedDisconnectHostId = null
            activeSession = null
        }
        notifyDisconnected()
    }

    /** Makes the check-then-set in [expectDisconnect] atomic against [clearActiveConnection]. */
    private val expectationLock = Any()

    fun getActiveBackend(): TerminalBackend? = activeSession?.backend

    /** The live session's backend when that session is on [hostId] and still connected. */
    fun connectedBackendFor(hostId: String): TerminalBackend? =
        activeSession?.takeIf { it.config.id == hostId && it.backend.isConnected() }?.backend

    /** Non-null only when the active session is SSH. */
    fun getActiveSshClient(): SshClient? = activeSession?.sshClient

    fun getActiveConfig(): SshConnectionConfig? = activeSession?.config

    fun isConnected(): Boolean = activeSession?.backend?.isConnected() == true

    /**
     * Marks the next disconnect of the terminal session as expected — a Play that reboots the
     * host, for instance — so the terminal shows it as a routine drop rather than an error.
     *
     * Armed only when the active session is on [hostId]: a reboot of any other host has no
     * disconnect here to explain, and a pending mark for it would mislabel whatever disconnect
     * of that host came later. Returns whether it was armed.
     */
    fun expectDisconnect(hostId: String): Boolean = synchronized(expectationLock) {
        if (activeSession?.config?.id != hostId) {
            return false
        }
        expectedDisconnectHostId = hostId
        true
    }

    /** Withdraws [expectDisconnect] for [hostId] — the command that would have caused it never ran. */
    fun cancelExpectedDisconnect(hostId: String) = synchronized(expectationLock) {
        if (expectedDisconnectHostId == hostId) {
            expectedDisconnectHostId = null
        }
    }

    /**
     * Consumes the expectation set by [expectDisconnect]: true only the first time it is checked
     * for the matching [hostId]. A mismatched or already-consumed call clears nothing further,
     * so a later, unrelated disconnect of the same host is not silently swallowed.
     */
    fun consumeExpectedDisconnect(hostId: String): Boolean = synchronized(expectationLock) {
        val expected = expectedDisconnectHostId == hostId
        if (expected) {
            expectedDisconnectHostId = null
        }
        expected
    }

    fun addListener(listener: ConnectionListener) {
        connectionListeners.add(listener)
    }

    fun removeListener(listener: ConnectionListener) {
        connectionListeners.remove(listener)
    }

    private fun notifyConnected() {
        connectionListeners.forEach { it.onConnected() }
    }

    private fun notifyDisconnected() {
        connectionListeners.forEach { it.onDisconnected() }
    }

    interface ConnectionListener {
        fun onConnected()
        fun onDisconnected()
    }
}
