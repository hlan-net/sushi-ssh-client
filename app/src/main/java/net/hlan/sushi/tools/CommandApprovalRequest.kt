package net.hlan.sushi.tools

/** A command an assistant asked for that the user has to approve before it runs. */
data class CommandApprovalRequest(
    val requestId: String,
    val hostId: String,
    val hostName: String,
    val command: String
)
