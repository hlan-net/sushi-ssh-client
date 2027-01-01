package net.hlan.sushi.tools

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.hlan.sushi.CommandSafety
import net.hlan.sushi.HostKind
import net.hlan.sushi.SecretRedactor
import net.hlan.sushi.SshCommandResult
import net.hlan.sushi.SshConnectionConfig
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * The tools Sushi offers an assistant app: list the hosts the user opened to it and run a
 * command on one of them.
 *
 * Independent of how the assistant reaches them — an AppFunctions service or an MCP endpoint is
 * a thin adapter over this class — and of Android, so the rules below are unit-tested directly:
 * - Only hosts from [RemoteToolsEnvironment.allowedHosts] exist for the assistant.
 * - [CommandSafety] decides what happens to a command: SAFE runs, CONFIRM waits for the user in
 *   Sushi through [approver], BLOCKED never runs.
 * - Output leaves the device, so it passes [SecretRedactor] and a length cap first. The command
 *   history keeps the raw result, as it does for every other source.
 *
 * A call waits [waitMs] for the command to finish. One that takes longer — usually because the
 * user has not answered the approval yet — returns [CommandToolStatus.PENDING] with a request
 * id, and the command carries on in [scope]; [commandResult] picks the result up.
 */
class RemoteTools(
    private val environment: RemoteToolsEnvironment,
    private val approver: CommandApprover,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val waitMs: Long = DEFAULT_WAIT_MS
) {
    private val pending = ConcurrentHashMap<String, Deferred<CommandToolResult>>()

    /** When each finished entry of [pending] finished, for [dropStaleResults]. */
    private val finishedAt = ConcurrentHashMap<String, Long>()

    /** Makes "is there room" and "take the room" one step for concurrent calls. */
    private val admission = Any()

    fun listHosts(): List<ToolHost> = environment.allowedHosts().map { host ->
        ToolHost(
            id = host.id,
            name = nameOf(host),
            connected = environment.connectedBackend(host.id)?.isConnected() == true
        )
    }

    /**
     * Run [command] on the host [hostRef] names, by id or — case-insensitively — by name.
     *
     * @param timeoutMs How long the command itself may run once it has started. The value comes
     * from the assistant, so it is kept within [MIN_COMMAND_TIMEOUT_MS]..[MAX_COMMAND_TIMEOUT_MS].
     */
    suspend fun runCommand(
        hostRef: String,
        command: String,
        timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS
    ): CommandToolResult {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            return CommandToolResult(CommandToolStatus.FAILED, "No command was given.")
        }
        val host = findHost(hostRef) ?: return CommandToolResult(
            CommandToolStatus.HOST_NOT_FOUND,
            "No host named \"$hostRef\" is open to assistants in Sushi."
        )
        val safety = CommandSafety.classify(trimmed)
        if (safety == CommandSafety.SafetyLevel.BLOCKED) {
            return CommandToolResult(
                CommandToolStatus.BLOCKED,
                "Sushi never runs this command for an assistant. The user can run it in the terminal."
            )
        }
        if (environment.connectedBackend(host.id)?.isConnected() != true) {
            return CommandToolResult(
                CommandToolStatus.NOT_CONNECTED,
                "Sushi is not connected to ${nameOf(host)}. Ask the user to open the connection in Sushi."
            )
        }

        val requestId = environment.newRequestId()
        val needsApproval = safety == CommandSafety.SafetyLevel.CONFIRM
        // Lazy, so the job exists to be counted before anything of it runs.
        val job = scope.async(start = CoroutineStart.LAZY) {
            if (needsApproval && !approved(CommandApprovalRequest(requestId, host.id, nameOf(host), trimmed))) {
                CommandToolResult(CommandToolStatus.DECLINED, "The user declined this command in Sushi.")
            } else {
                execute(host, trimmed, timeoutMs.coerceIn(MIN_COMMAND_TIMEOUT_MS, MAX_COMMAND_TIMEOUT_MS))
            }
        }
        val admitted = synchronized(admission) {
            dropStaleResults()
            if (pending.size >= MAX_PENDING) {
                false
            } else {
                pending[requestId] = job
                true
            }
        }
        if (!admitted) {
            job.cancel()
            return CommandToolResult(
                CommandToolStatus.FAILED,
                "Too many commands are waiting for approval or collection in Sushi. Collect or wait for those first."
            )
        }
        job.invokeOnCompletion { finishedAt[requestId] = environment.now() }
        job.start()
        return await(requestId, job)
    }

    /** The result of a command an earlier call left [CommandToolStatus.PENDING]. */
    suspend fun commandResult(requestId: String): CommandToolResult {
        synchronized(admission) { dropStaleResults() }
        val job = pending[requestId] ?: return alreadyCollected()
        return await(requestId, job)
    }

    /**
     * Forget finished results nobody collected within [RESULT_RETENTION_MS], so an assistant that
     * abandons its requests does not grow the map. A command still waiting or running is never
     * dropped — that would not stop it; [MAX_PENDING] bounds those instead.
     */
    private fun dropStaleResults() {
        val cutoff = environment.now() - RESULT_RETENTION_MS
        finishedAt.forEach { (requestId, finished) ->
            val job = pending[requestId]
            if (job == null || (finished < cutoff && pending.remove(requestId, job))) {
                finishedAt.remove(requestId)
            }
        }
    }

    private fun alreadyCollected() = CommandToolResult(
        CommandToolStatus.UNKNOWN_REQUEST,
        "No pending command has this request id. A result can be collected once."
    )

    private suspend fun await(requestId: String, job: Deferred<CommandToolResult>): CommandToolResult {
        // The timeout ends the wait, not the command: `job` lives in `scope`.
        val result = withTimeoutOrNull(waitMs) {
            try {
                job.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No exception text: what it quotes cannot be checked against the command here.
                CommandToolResult(CommandToolStatus.FAILED, "The command failed inside Sushi.")
            }
        }
        if (result == null) {
            return CommandToolResult(
                CommandToolStatus.PENDING,
                "Waiting for the user's approval in Sushi, or still running. Ask for the result again.",
                requestId = requestId
            )
        }
        // Removed with the job as the expected value, so of two callers that waited on the same
        // request only one takes the result away.
        if (!pending.remove(requestId, job)) return alreadyCollected()
        finishedAt.remove(requestId)
        return result
    }

    private suspend fun approved(request: CommandApprovalRequest): Boolean = try {
        approver.approve(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // An approver that cannot ask has not obtained a yes.
        false
    }

    private suspend fun execute(
        host: SshConnectionConfig,
        command: String,
        timeoutMs: Long
    ): CommandToolResult {
        // Both looked up again: the approval can take minutes, in which the user may have closed
        // the host to assistants or the connection may have gone.
        if (environment.allowedHosts().none { it.id == host.id }) {
            return CommandToolResult(
                CommandToolStatus.HOST_NOT_FOUND,
                "${nameOf(host)} is no longer open to assistants in Sushi."
            )
        }
        // The connection is checked on the thread that runs the command, as its last step before
        // it: a queued dispatcher must not turn the check into an old answer. The check and the
        // call are still two steps. Over SSH a session closed in between fails the exec channel;
        // the local shell has no such tie (it runs commands without a session, as Plays do), so
        // there a disconnect in that instant lets this one, already admitted, command through.
        val result = withContext(ioDispatcher) {
            val backend = environment.connectedBackend(host.id)?.takeIf { it.isConnected() }
                ?: return@withContext null
            runCatching { backend.execCommand(command, timeoutMs) }
                .getOrElse { e -> SshCommandResult(false, null, e.message.orEmpty(), dispatched = false) }
        } ?: return CommandToolResult(
            CommandToolStatus.NOT_CONNECTED,
            "Sushi lost the connection to ${nameOf(host)} before the command ran."
        )
        if (!result.dispatched) {
            return CommandToolResult(
                CommandToolStatus.FAILED,
                "The command did not start: ${outgoingOutput(command, result.message)}"
            )
        }
        runCatching { environment.recordCommand(host, command, result) }
        // No exit status from a command that did not succeed: it was cut off, usually by its
        // timeout, and did not finish as far as Sushi can tell.
        // JSch reports -1 for a channel that closed before an exit status arrived.
        val finished = result.success || (result.exitStatus ?: NO_EXIT_STATUS) >= 0
        return CommandToolResult(
            status = if (finished) CommandToolStatus.COMPLETED else CommandToolStatus.INCOMPLETE,
            output = outgoingOutput(command, result.message),
            exitStatus = result.exitStatus
        )
    }

    private fun findHost(hostRef: String): SshConnectionConfig? {
        val ref = hostRef.trim()
        if (ref.isEmpty()) return null
        val hosts = environment.allowedHosts()
        return hosts.firstOrNull { it.id == ref }
            // A name two hosts share names neither: the assistant has to use the id.
            ?: hosts.filter { nameOf(it).equals(ref, ignoreCase = true) }.singleOrNull()
    }

    private fun nameOf(host: SshConnectionConfig): String = when {
        host.alias.isNotBlank() -> host.alias
        host.kind == HostKind.LOCAL -> LOCAL_NAME
        // Not the address: a host the user never named is told apart by its id.
        else -> "$UNNAMED_PREFIX ${host.id.take(UNNAMED_ID_CHARS)}"
    }

    companion object {
        const val DEFAULT_WAIT_MS = 60_000L
        const val DEFAULT_COMMAND_TIMEOUT_MS = 30_000L
        const val MIN_COMMAND_TIMEOUT_MS = 1_000L
        const val MAX_COMMAND_TIMEOUT_MS = 5 * 60_000L

        /** Longest output handed to an assistant, in characters. */
        const val MAX_OUTPUT_CHARS = 8_000

        /** Most commands that may be waiting or uncollected at once. */
        const val MAX_PENDING = 16

        /** How long a finished result waits to be collected before it is forgotten. */
        const val RESULT_RETENTION_MS = 10 * 60_000L

        /** Room kept for the omission marker, which carries a count of up to ten digits. */
        private const val OMISSION_MARKER_CHARS = 48

        private const val NO_EXIT_STATUS = -1
        private const val LOCAL_NAME = "Local shell"
        private const val UNNAMED_PREFIX = "Unnamed host"
        private const val UNNAMED_ID_CHARS = 8

        /**
         * [output] as it may leave the device: withheld whole when [command] reads a secret
         * source, otherwise with recognisable secrets redacted and the middle cut out when it
         * is longer than [MAX_OUTPUT_CHARS], marker included — the start and the end are where a command says
         * what it did and how it ended.
         */
        internal fun outgoingOutput(command: String, output: String): String {
            if (SecretRedactor.readsSecretSource(command)) return SecretRedactor.WITHHELD_OUTPUT
            // Redact before cutting, so a secret straddling the cut leaves no half behind.
            val redacted = SecretRedactor.redact(output)
            if (redacted.length <= MAX_OUTPUT_CHARS) return redacted
            val half = (MAX_OUTPUT_CHARS - OMISSION_MARKER_CHARS) / 2
            val omitted = redacted.length - 2 * half
            return redacted.take(half) + "\n[… $omitted characters omitted …]\n" + redacted.takeLast(half)
        }
    }
}
