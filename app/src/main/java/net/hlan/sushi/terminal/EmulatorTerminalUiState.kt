package net.hlan.sushi.terminal

/**
 * Everything the new terminal's status bar and key row draw.
 *
 * @param hostLabel the host the session is, or would be, on; null when none is configured.
 * @param ctrlArmed Ctrl was tapped and applies to the next key, from the row or the keyboard.
 * @param menuOpen the key row's overflow menu is showing.
 */
data class EmulatorTerminalUiState(
    val status: TerminalConnectionStatus = TerminalConnectionStatus.DISCONNECTED,
    val hostLabel: String? = null,
    val ctrlArmed: Boolean = false,
    val menuOpen: Boolean = false
) {
    /** Keys reach a session only while there is one. */
    val canInput: Boolean get() = status == TerminalConnectionStatus.CONNECTED

    /** Nothing to end or start while a connection attempt is running. */
    val actionEnabled: Boolean
        get() = status != TerminalConnectionStatus.CONNECTING && status != TerminalConnectionStatus.RETRYING
}
