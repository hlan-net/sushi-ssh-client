package net.hlan.sushi.terminal

/** What the terminal's status bar says about the session. */
enum class TerminalConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    RETRYING,
    CONNECTED,
    LOST
}
