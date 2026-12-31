package net.hlan.sushi.tools

/** How a [RemoteTools] command call ended, or where it stands. */
enum class CommandToolStatus {
    /** The command ran; see the exit status and output. */
    COMPLETED,

    /**
     * The command reached the shell but no exit status came back, typically because it ran past
     * its timeout. It may still be running and may have had effects.
     */
    INCOMPLETE,

    /** Waiting for the user's approval in Sushi, or still running; ask again with the request id. */
    PENDING,

    /** The user declined the command. It did not run. */
    DECLINED,

    /** [net.hlan.sushi.CommandSafety] never allows this command. It did not run. */
    BLOCKED,

    /** No host with that id or name is open to assistants. */
    HOST_NOT_FOUND,

    /** The host is known but Sushi has no open connection to it. */
    NOT_CONNECTED,

    /** The command could not be started or the connection failed underneath it. */
    FAILED,

    /** No pending command has that request id. */
    UNKNOWN_REQUEST
}
