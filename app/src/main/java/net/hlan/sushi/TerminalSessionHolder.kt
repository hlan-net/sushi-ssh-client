package net.hlan.sushi

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Singleton holder for the active terminal session.
 * Keeps a typed SshClient reference alongside the TerminalBackend so that
 * SSH-only callers (ConversationManager, SettingsActivity) continue to work
 * without being forced onto the interface.
 */
object TerminalSessionHolder {
    // Written on the main thread, read from IO coroutines (ConversationViewModel, a Play's
    // expectDisconnect) and the foreground service, so the references are volatile.
    @Volatile private var activeBackend: TerminalBackend? = null
    @Volatile private var activeSshClient: SshClient? = null
    @Volatile private var activeHostConfig: SshConnectionConfig? = null

    // Copy-on-write: a listener may add or remove listeners (itself included) from inside a
    // callback, which would throw ConcurrentModificationException on a plain list mid-iteration.
    private val connectionListeners = CopyOnWriteArrayList<ConnectionListener>()

    // Set from a Play's IO coroutine, read on the main thread by TerminalActivity.
    @Volatile
    private var expectedDisconnectHostId: String? = null

    fun setActiveConnection(backend: TerminalBackend, config: SshConnectionConfig) {
        activeBackend = backend
        activeSshClient = backend as? SshClient
        activeHostConfig = config
        notifyConnected()
    }

    fun clearActiveConnection() {
        // An expectation only ever belongs to the active session, so it ends with it — it must not
        // survive to misclassify a later, unrelated disconnect.
        synchronized(expectationLock) {
            expectedDisconnectHostId = null
            activeHostConfig = null
        }
        activeBackend = null
        activeSshClient = null
        notifyDisconnected()
    }

    /** Makes the check-then-set in [expectDisconnect] atomic against [clearActiveConnection]. */
    private val expectationLock = Any()

    fun getActiveBackend(): TerminalBackend? = activeBackend

    /** Non-null only when the active session is SSH. */
    fun getActiveSshClient(): SshClient? = activeSshClient

    fun getActiveConfig(): SshConnectionConfig? = activeHostConfig

    fun isConnected(): Boolean = activeBackend?.isConnected() == true

    /**
     * Marks the next disconnect of the terminal session as expected — a Play that reboots the
     * host, for instance — so the terminal shows it as a routine drop rather than an error.
     *
     * Armed only when the active session is on [hostId]: a reboot of any other host has no
     * disconnect here to explain, and a pending mark for it would mislabel whatever disconnect
     * of that host came later. Returns whether it was armed.
     */
    fun expectDisconnect(hostId: String): Boolean = synchronized(expectationLock) {
        if (activeHostConfig?.id != hostId) {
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
