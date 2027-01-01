package net.hlan.sushi.tools

/**
 * A saved host as an assistant sees it: enough to name it in a later call and to know whether a
 * command can run there now. Carries no address, user name or credential.
 */
data class ToolHost(
    val id: String,
    val name: String,
    val connected: Boolean
)
