package net.hlan.sushi.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.hlan.sushi.HostKind
import net.hlan.sushi.SecretRedactor
import net.hlan.sushi.SshCommandResult
import net.hlan.sushi.SshConnectResult
import net.hlan.sushi.SshConnectionConfig
import net.hlan.sushi.TerminalBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * [RemoteTools] against a scripted backend and approver: which commands run, which wait for the
 * user, which never run, and what of their output is handed to the assistant.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteToolsTest {

    private class Backend(var connected: Boolean = true) : TerminalBackend {
        val executed = mutableListOf<String>()
        val timeouts = mutableListOf<Long>()
        val results = mutableMapOf<String, SshCommandResult>()
        var failWith: Exception? = null

        override fun execCommand(
            command: String,
            timeoutMs: Long,
            onChunk: ((String) -> Unit)?
        ): SshCommandResult {
            failWith?.let { throw it }
            executed.add(command)
            timeouts.add(timeoutMs)
            return results[command] ?: SshCommandResult(true, 0, "ok: $command")
        }

        override fun connect(
            onLine: (String) -> Unit,
            streamMode: Boolean,
            onConnectionClosed: (() -> Unit)?
        ): SshConnectResult = SshConnectResult(true, "connected")

        override fun isConnected(): Boolean = connected
        override fun sendText(text: String) = SshCommandResult(true, 0, "")
        override fun sendCommand(command: String) = SshCommandResult(true, 0, "")
        override fun sendCtrlC() = Unit
        override fun sendCtrlD() = Unit
        override fun resizePty(col: Int, row: Int, widthPx: Int, heightPx: Int) = Unit
        override fun disconnect() = Unit
    }

    private class Environment(
        var hosts: List<SshConnectionConfig>,
        val backends: MutableMap<String, Backend> = mutableMapOf()
    ) : RemoteToolsEnvironment {
        val recorded = mutableListOf<Pair<String, SshCommandResult>>()
        private var nextId = 0

        override fun allowedHosts(): List<SshConnectionConfig> = hosts
        override fun connectedBackend(hostId: String): TerminalBackend? = backends[hostId]
        override fun recordCommand(host: SshConnectionConfig, command: String, result: SshCommandResult) {
            recorded.add(command to result)
        }
        override fun newRequestId(): String = "req-${++nextId}"
        var time = 0L
        override fun now(): Long = time
    }

    /** Holds what is dispatched to it until [release], like an I/O pool with no free thread. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val queued = mutableListOf<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued.add(block)
        }

        fun release() {
            val blocks = queued.toList()
            queued.clear()
            blocks.forEach { it.run() }
        }
    }

    private class Approver(var answer: Boolean = true) : CommandApprover {
        val asked = mutableListOf<CommandApprovalRequest>()
        var gate: CompletableDeferred<Boolean>? = null
        var failWith: Exception? = null

        override suspend fun approve(request: CommandApprovalRequest): Boolean {
            asked.add(request)
            failWith?.let { throw it }
            return gate?.await() ?: answer
        }
    }

    private fun host(id: String, alias: String, address: String = "$id.example.org") = SshConnectionConfig(
        id = id,
        alias = alias,
        host = address,
        port = 22,
        username = "lari",
        password = "hunter2"
    )

    private val web = host("h1", "Web")
    private val db = host("h2", "Database")
    private val backend = Backend()
    private val environment = Environment(listOf(web, db), mutableMapOf("h1" to backend))
    private val approver = Approver()

    private fun TestScope.tools() = RemoteTools(
        environment = environment,
        approver = approver,
        scope = backgroundScope,
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )

    @Test
    fun listHosts_namesAllowedHostsWithoutAddressOrCredentials() = runTest {
        val hosts = tools().listHosts()

        assertEquals(
            listOf(ToolHost("h1", "Web", connected = true), ToolHost("h2", "Database", connected = false)),
            hosts
        )
        val rendered = hosts.toString()
        assertFalse(rendered.contains("example.org"))
        assertFalse(rendered.contains("hunter2"))
        assertFalse(rendered.contains("lari"))
    }

    @Test
    fun listHosts_namesAnUnnamedHostByIdNotAddress() = runTest {
        val unnamed = host("0a1b2c3d-ffff", "", address = "10.0.0.5")
        val local = SshConnectionConfig(
            kind = HostKind.LOCAL, id = "h4", host = "", port = 0, username = "", password = ""
        )
        val tools = RemoteTools(Environment(listOf(unnamed, local)), approver, backgroundScope)

        assertEquals(listOf("Unnamed host 0a1b2c3d", "Local shell"), tools.listHosts().map { it.name })
    }

    @Test
    fun safeCommand_runsWithoutAskingAndIsRecorded() = runTest {
        backend.results["df -h"] = SshCommandResult(true, 0, "/dev/sda1 40% /")

        val result = tools().runCommand("h1", "  df -h ")

        assertEquals(CommandToolResult(CommandToolStatus.COMPLETED, "/dev/sda1 40% /", exitStatus = 0), result)
        assertEquals(listOf("df -h"), backend.executed)
        assertTrue(approver.asked.isEmpty())
        assertEquals(listOf("df -h"), environment.recorded.map { it.first })
    }

    @Test
    fun failedCommand_isCompletedWithItsExitStatus() = runTest {
        backend.results["ls /nope"] = SshCommandResult(false, 2, "ls: cannot access '/nope'")

        val result = tools().runCommand("h1", "ls /nope")

        assertEquals(CommandToolStatus.COMPLETED, result.status)
        assertEquals(2, result.exitStatus)
    }

    @Test
    fun host_isFoundByNameIgnoringCase() = runTest {
        val result = tools().runCommand(" web ", "uptime")

        assertEquals(CommandToolStatus.COMPLETED, result.status)
    }

    @Test
    fun unknownHost_isNotFoundAndNothingRuns() = runTest {
        val result = tools().runCommand("mail", "uptime")

        assertEquals(CommandToolStatus.HOST_NOT_FOUND, result.status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun nameSharedByTwoHosts_namesNeither() = runTest {
        val twin = Environment(listOf(web, host("h9", "web")), mutableMapOf("h1" to backend, "h9" to Backend()))
        val tools = RemoteTools(twin, approver, backgroundScope, StandardTestDispatcher(testScheduler))

        assertEquals(CommandToolStatus.HOST_NOT_FOUND, tools.runCommand("Web", "uptime").status)
        assertEquals(CommandToolStatus.COMPLETED, tools.runCommand("h9", "uptime").status)
    }

    @Test
    fun blockedCommand_neverRunsAndIsNotOfferedForApproval() = runTest {
        val result = tools().runCommand("h1", "sudo shutdown -h now")

        assertEquals(CommandToolStatus.BLOCKED, result.status)
        assertTrue(backend.executed.isEmpty())
        assertTrue(approver.asked.isEmpty())
        assertTrue(environment.recorded.isEmpty())
    }

    @Test
    fun emptyCommand_fails() = runTest {
        assertEquals(CommandToolStatus.FAILED, tools().runCommand("h1", "   ").status)
    }

    @Test
    fun hostWithoutConnection_isNotConnected() = runTest {
        val result = tools().runCommand("h2", "uptime")

        assertEquals(CommandToolStatus.NOT_CONNECTED, result.status)
        assertTrue(result.output.contains("Database"))
    }

    @Test
    fun confirmCommand_runsAfterTheUserApproves() = runTest {
        val result = tools().runCommand("h1", "systemctl restart nginx")

        assertEquals(CommandToolStatus.COMPLETED, result.status)
        assertEquals(
            listOf(CommandApprovalRequest("req-1", "h1", "Web", "systemctl restart nginx")),
            approver.asked
        )
        assertEquals(listOf("systemctl restart nginx"), backend.executed)
    }

    @Test
    fun confirmCommand_declinedDoesNotRunAndIsNotRecorded() = runTest {
        approver.answer = false

        val result = tools().runCommand("h1", "systemctl restart nginx")

        assertEquals(CommandToolStatus.DECLINED, result.status)
        assertTrue(backend.executed.isEmpty())
        assertTrue(environment.recorded.isEmpty())
    }

    @Test
    fun approverThatFails_countsAsDeclined() = runTest {
        approver.failWith = IllegalStateException("no notification permission")

        val result = tools().runCommand("h1", "systemctl restart nginx")

        assertEquals(CommandToolStatus.DECLINED, result.status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun slowApproval_returnsPendingAndTheResultIsCollectedLater() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()

        val first = tools.runCommand("h1", "systemctl restart nginx")

        assertEquals(CommandToolStatus.PENDING, first.status)
        assertEquals("req-1", first.requestId)
        assertTrue(backend.executed.isEmpty())

        // Still unanswered: asking again waits and reports pending again.
        assertEquals(CommandToolStatus.PENDING, tools.commandResult("req-1").status)

        gate.complete(true)
        val collected = tools.commandResult("req-1")

        assertEquals(CommandToolStatus.COMPLETED, collected.status)
        assertNull(collected.requestId)
        assertEquals(listOf("systemctl restart nginx"), backend.executed)
        assertEquals(CommandToolStatus.UNKNOWN_REQUEST, tools.commandResult("req-1").status)
    }

    @Test
    fun connectionLostWhileWaitingForApproval_doesNotRun() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()

        assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)
        backend.connected = false
        gate.complete(true)

        assertEquals(CommandToolStatus.NOT_CONNECTED, tools.commandResult("req-1").status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun hostClosedToAssistantsWhileWaitingForApproval_doesNotRun() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()

        assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)
        environment.hosts = listOf(db)
        gate.complete(true)

        assertEquals(CommandToolStatus.HOST_NOT_FOUND, tools.commandResult("req-1").status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun twoCallersWaitingOnOneRequest_onlyOneCollectsTheResult() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()
        assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)

        val first = async { tools.commandResult("req-1") }
        val second = async { tools.commandResult("req-1") }
        runCurrent()
        gate.complete(true)

        assertEquals(
            listOf(CommandToolStatus.COMPLETED, CommandToolStatus.UNKNOWN_REQUEST),
            listOf(first.await().status, second.await().status).sortedBy { it.ordinal }
        )
        assertEquals(listOf("systemctl restart nginx"), backend.executed)
    }

    @Test
    fun shellHistory_isWithheld() = runTest {
        backend.results["history"] = SshCommandResult(true, 0, "  1  mysql -pS3cret")

        assertEquals(SecretRedactor.WITHHELD_OUTPUT, tools().runCommand("h1", "history").output)
    }

    @Test
    fun commandCutOffWithoutExitStatus_isIncompleteAndStillRecorded() = runTest {
        backend.results["sleep 600"] = SshCommandResult(false, null, "Command timed out")

        val result = tools().runCommand("h1", "sleep 600")

        assertEquals(CommandToolStatus.INCOMPLETE, result.status)
        assertEquals(listOf("sleep 600"), environment.recorded.map { it.first })
    }

    @Test
    fun channelClosedBeforeAnExitStatus_isIncomplete() = runTest {
        backend.results["uptime"] = SshCommandResult(false, -1, "")

        assertEquals(CommandToolStatus.INCOMPLETE, tools().runCommand("h1", "uptime").status)
    }

    @Test
    fun failureDiagnostic_isRedacted() = runTest {
        backend.results["uptime"] = SshCommandResult(
            false, null, "proxy https://ops:s3cretpw@proxy.example.org refused", dispatched = false
        )

        val result = tools().runCommand("h1", "uptime")

        assertEquals(CommandToolStatus.FAILED, result.status)
        assertFalse(result.output.contains("s3cretpw"))
    }

    @Test
    fun failureDiagnosticOfASecretSource_isWithheld() = runTest {
        backend.results["printenv"] = SshCommandResult(false, null, "TOKEN=abc exec failed", dispatched = false)

        val result = tools().runCommand("h1", "printenv")

        assertEquals(CommandToolStatus.FAILED, result.status)
        assertFalse(result.output.contains("TOKEN=abc"))
    }

    @Test
    fun finishedResultNobodyCollected_isForgottenAfterRetention() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()
        assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)
        gate.complete(true)
        runCurrent()

        environment.time = RemoteTools.RESULT_RETENTION_MS + 1

        assertEquals(CommandToolStatus.UNKNOWN_REQUEST, tools.commandResult("req-1").status)
    }

    @Test
    fun retention_countsFromWhenTheCommandFinishedNotStarted() = runTest {
        val gate = CompletableDeferred<Boolean>()
        approver.gate = gate
        val tools = tools()
        assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)

        // Approved only after the retention time has passed since the request.
        environment.time = RemoteTools.RESULT_RETENTION_MS + 1
        gate.complete(true)
        runCurrent()
        environment.time += 1_000

        assertEquals(CommandToolStatus.COMPLETED, tools.commandResult("req-1").status)
    }

    @Test
    fun unansweredApprovals_areBoundedAndNeverDropped() = runTest {
        approver.gate = CompletableDeferred()
        val tools = tools()
        repeat(RemoteTools.MAX_PENDING) {
            assertEquals(CommandToolStatus.PENDING, tools.runCommand("h1", "systemctl restart nginx").status)
        }
        environment.time = RemoteTools.RESULT_RETENTION_MS + 1

        assertEquals(CommandToolStatus.FAILED, tools.runCommand("h1", "uptime").status)
        assertEquals(CommandToolStatus.PENDING, tools.commandResult("req-1").status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun timeoutFromTheAssistant_isKeptWithinBounds() = runTest {
        val tools = tools()

        tools.runCommand("h1", "uptime", timeoutMs = -5)
        tools.runCommand("h1", "uptime", timeoutMs = Long.MAX_VALUE)

        assertEquals(
            listOf(RemoteTools.MIN_COMMAND_TIMEOUT_MS, RemoteTools.MAX_COMMAND_TIMEOUT_MS),
            backend.timeouts
        )
    }

    @Test
    fun connectionLostWhileTheCommandWaitsForAThread_doesNotRun() = runTest {
        val held = HeldDispatcher()
        val tools = RemoteTools(environment, approver, backgroundScope, held)

        val call = async { tools.runCommand("h1", "uptime") }
        // Admitted and handed to the I/O dispatcher, which has not run it yet.
        runCurrent()
        backend.connected = false
        held.release()
        val result = call.await()

        assertEquals(CommandToolStatus.NOT_CONNECTED, result.status)
        assertTrue(backend.executed.isEmpty())
    }

    @Test
    fun unknownRequestId_isReported() = runTest {
        assertEquals(CommandToolStatus.UNKNOWN_REQUEST, tools().commandResult("req-404").status)
    }

    @Test
    fun commandThatNeverReachedTheShell_failsAndIsNotRecorded() = runTest {
        backend.results["uptime"] = SshCommandResult(false, null, "channel is not opened", dispatched = false)

        val result = tools().runCommand("h1", "uptime")

        assertEquals(CommandToolStatus.FAILED, result.status)
        assertTrue(environment.recorded.isEmpty())
    }

    @Test
    fun backendThatThrows_fails() = runTest {
        backend.failWith = IllegalStateException("session is down")

        val result = tools().runCommand("h1", "uptime")

        assertEquals(CommandToolStatus.FAILED, result.status)
        assertTrue(result.output.contains("session is down"))
    }

    @Test
    fun secretSource_isWithheldFromTheAssistantButRecordedRaw() = runTest {
        backend.results["printenv"] = SshCommandResult(true, 0, "DATABASE_URL=postgres://u:p@db/x")

        val result = tools().runCommand("h1", "printenv")

        assertEquals(CommandToolStatus.COMPLETED, result.status)
        assertEquals(SecretRedactor.WITHHELD_OUTPUT, result.output)
        assertEquals("DATABASE_URL=postgres://u:p@db/x", environment.recorded.single().second.message)
    }

    @Test
    fun recognisableSecrets_areRedactedInOrdinaryOutput() = runTest {
        backend.results["git remote -v"] =
            SshCommandResult(true, 0, "origin https://x:ghp_0123456789abcdefghijklmnopqrstuvwxyz@github.com/a/b")

        val result = tools().runCommand("h1", "git remote -v")

        assertFalse(result.output.contains("ghp_0123456789"))
        assertTrue(result.output.contains(SecretRedactor.REDACTED))
    }

    @Test
    fun longOutput_keepsItsStartAndEnd() {
        val output = "START" + "x".repeat(20_000) + "END"

        val outgoing = RemoteTools.outgoingOutput("dmesg", output)

        assertTrue(outgoing.startsWith("START"))
        assertTrue(outgoing.endsWith("END"))
        assertTrue(outgoing.contains("12056 characters omitted"))
        assertTrue(outgoing.length <= RemoteTools.MAX_OUTPUT_CHARS)
    }
}
