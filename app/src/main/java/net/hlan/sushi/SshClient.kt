package net.hlan.sushi

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchChangedHostKeyException
import com.jcraft.jsch.JSchRevokedHostKeyException
import com.jcraft.jsch.JSchUnknownHostKeyException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

enum class HostKind { SSH, LOCAL }

enum class SshAuthPreference(val value: String) {
    AUTO("auto"),
    PASSWORD("password"),
    KEY("key");

    companion object {
        fun from(value: String?): SshAuthPreference {
            return entries.firstOrNull { it.value == value } ?: AUTO
        }
    }
}

data class SshConnectionConfig(
    val kind: HostKind = HostKind.SSH,
    val id: String = java.util.UUID.randomUUID().toString(),
    val alias: String = "",
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val authPreference: String? = SshAuthPreference.AUTO.value,
    val privateKey: String? = null,
    val jumpEnabled: Boolean = false,
    val jumpHostId: String? = null,
    val jumpHost: String = "",
    val jumpPort: Int = 22,
    val jumpUsername: String = "",
    val jumpPassword: String = "",
    val jumpAuthPreference: String? = SshAuthPreference.AUTO.value,
    val startupCommand: String? = null
) {
    fun hasJumpServer(): Boolean = jumpEnabled && (
        !jumpHostId.isNullOrBlank() || (jumpHost.isNotBlank() && jumpUsername.isNotBlank())
    )

    fun resolvedAuthPreference(): SshAuthPreference = SshAuthPreference.from(authPreference)

    fun resolvedJumpAuthPreference(): SshAuthPreference = SshAuthPreference.from(jumpAuthPreference)

    /** The command to send once the shell is up, or null when the host has none. */
    fun resolvedStartupCommand(): String? = startupCommand?.trim()?.takeIf { it.isNotEmpty() }

    fun displayTarget(): String {
        val core = when {
            kind == HostKind.LOCAL -> alias.ifBlank { "Local shell" }
            alias.isNotBlank() -> "$alias ($username@$host:$port)"
            else -> "$username@$host:$port"
        }
        val kindLabel = if (kind == HostKind.LOCAL) "local" else "ssh"
        return "$core · $kindLabel"
    }
}

enum class ConnectFailure {
    NETWORK,            // DNS / TCP refused / unreachable
    TIMEOUT,            // TCP or SSH handshake timed out
    AUTH_KEY,           // Public-key authentication rejected
    AUTH_PASSWORD,      // Password authentication rejected
    AUTH_KEY_PASSPHRASE, // Wrong local passphrase for an encrypted private key
    HOST_KEY_MISMATCH,  // Remote host key has changed since it was trusted — do not connect
    HOST_KEY_UNTRUSTED, // User declined to trust an unknown host key (or the prompt timed out)
    JUMP_FAILED,        // Jump / bastion server connection failed
    CHANNEL_FAILED,     // Session authenticated but shell channel failed to open
    KEYBOARD_INTERACTIVE_REJECTED,  // The user answered the server's sign-in prompts; it said no
    KEYBOARD_INTERACTIVE_CANCELLED, // The user cancelled the server's sign-in prompts, or let them time out
    UNKNOWN;            // Unclassified error

    /**
     * HOST_KEY_UNTRUSTED is deliberately absent: declining a host key is a considered refusal,
     * not a transient error, and auto-reconnecting would re-show the trust dialog the user just
     * cancelled. The banner's Retry button remains the way back in.
     */
    val isRetryable: Boolean
        get() = this == NETWORK || this == TIMEOUT || this == UNKNOWN ||
            this == AUTH_KEY_PASSPHRASE
}

data class SshConnectResult(
    val success: Boolean,
    val message: String,
    val reason: ConnectFailure = ConnectFailure.UNKNOWN
)

private class ConnectionFailureException(
    val reason: ConnectFailure,
    cause: Throwable
) : Exception(cause.message, cause)

data class SshCommandResult(
    val success: Boolean,
    val exitStatus: Int?,
    val message: String,
    /**
     * Whether the command actually reached the shell.
     *
     * False only when it never got that far — no session, or the exec channel could not be
     * opened. A command that timed out is still dispatched: it ran and may have had side
     * effects, so it belongs in the command history even though no exit status came back.
     */
    val dispatched: Boolean = true,
    /**
     * Whether [message] is less than the command printed: the output outgrew what
     * [BoundedOutputBuffer] keeps, and the middle was replaced by a line saying so.
     */
    val truncated: Boolean = false
)

data class SftpUploadResult(
    val success: Boolean,
    val message: String
)

data class SftpDownloadResult(
    val success: Boolean,
    val message: String
)

class SshClient(
    private val config: SshConnectionConfig,
    private val userInfo: UserInfo,
    private val knownHostsFile: File
) : TerminalBackend {
    private var session: Session? = null
    private var jumpSession: Session? = null
    private var jumpForwardPort: Int? = null
    private var shellChannel: ChannelShell? = null
    private var shellInput: OutputStream? = null
    private var shellReaderThread: Thread? = null

    /**
     * Each hop's keyboard-interactive answerer from the latest connect, kept so a failed connect
     * can tell "the user cancelled" and "the server rejected what the user typed" apart from an
     * ordinary password failure. Set in [configureSession].
     */
    private var targetKeyboardInteractive: KeyboardInteractiveUserInfo? = null
    private var jumpKeyboardInteractive: KeyboardInteractiveUserInfo? = null

    /** Internal rather than private so [classifyException] can take it as a parameter. */
    internal data class AuthPlan(
        val shouldUseKey: Boolean,
        val shouldUsePassword: Boolean
    )

    private data class JumpSessionResult(
        val session: Session,
        val forwardedPort: Int
    )

    override fun connect(
        onLine: (String) -> Unit,
        streamMode: Boolean,
        onConnectionClosed: (() -> Unit)?
    ): SshConnectResult {
        var newChannel: ChannelShell? = null
        var sessionPair: ConnectedSessionPair? = null
        return runCatching {
            val pair = createConnectedSession()
            sessionPair = pair

            val createdChannel = openShellChannel(pair.targetSession)
            newChannel = createdChannel

            val inputStream = createdChannel.inputStream
                ?: throw IllegalStateException("Shell input stream unavailable")
            val outputStream = createdChannel.outputStream
                ?: throw IllegalStateException("Shell output stream unavailable")

            jumpSession = pair.jumpSession
            jumpForwardPort = pair.jumpForwardedPort
            session = pair.targetSession
            shellChannel = createdChannel
            shellInput = outputStream
            startShellReader(inputStream, onLine, streamMode, onConnectionClosed)
            SshConnectResult(true, "Connected")
        }.getOrElse { error ->
            newChannel?.disconnect()
            sessionPair?.targetSession?.disconnect()
            sessionPair?.jumpSession?.disconnect()
            jumpForwardPort = null
            jumpSession = null
            session = null
            shellChannel = null
            shellInput = null
            shellReaderThread = null
            val reason = (error as? ConnectionFailureException)?.reason
                ?: classifyException(error, runCatching { resolveAuthPlan(config) }.getOrNull())
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "Unable to connect. Check host and credentials."
            SshConnectResult(false, message, reason)
        }
    }

    private fun resolveAuthPlan(config: SshConnectionConfig): AuthPlan =
        resolveAuthPlan(config.resolvedAuthPreference(), !config.privateKey.isNullOrBlank())

    /**
     * The jump host is a saved host in its own right, so its methods come from *its* auth
     * preference — not the target's.
     *
     * Deriving them from the target meant a key-auth target suppressed the bastion's password:
     * [establishJumpSession] skipped `setPassword`, JSch fell through to its UserInfo, which
     * declines to prompt, and the connection died as `Auth cancel for methods
     * 'publickey,password'` behind a "check bastion host settings" banner.
     *
     * The private key stays app-wide (`SshSettings.getPrivateKey`), so both plans read the same
     * key; only the preference differs.
     */
    internal fun resolveJumpAuthPlan(config: SshConnectionConfig): AuthPlan =
        resolveAuthPlan(config.resolvedJumpAuthPreference(), !config.privateKey.isNullOrBlank())

    internal fun resolveAuthPlan(
        authPreference: SshAuthPreference,
        hasPrivateKey: Boolean
    ): AuthPlan {
        check(!(authPreference == SshAuthPreference.KEY && !hasPrivateKey)) {
            "SSH key preferred but no private key is configured."
        }

        return AuthPlan(
            shouldUseKey = when (authPreference) {
                SshAuthPreference.AUTO -> hasPrivateKey
                SshAuthPreference.PASSWORD -> false
                SshAuthPreference.KEY -> true
            },
            shouldUsePassword = when (authPreference) {
                SshAuthPreference.AUTO -> true
                SshAuthPreference.PASSWORD -> true
                SshAuthPreference.KEY -> false
            }
        )
    }

    /**
     * Unlocks an encrypted key here rather than letting JSch prompt during `connect()`.
     *
     * JSch gives no way to tell a wrong passphrase from a key the server refused: on a failed
     * decrypt `UserAuthPublicKey` silently retries a few times and then reports an ordinary
     * authentication failure, with no distinguishing message and no typed exception. Decrypting
     * the key ourselves turns that into a definite answer, and lets the error surface before any
     * network round-trip. The verified passphrase is then handed to JSch, so it has no reason to
     * call back into [userInfo] mid-connect for this.
     */
    private fun addPrivateKeyIdentity(jsch: JSch, shouldUseKey: Boolean) {
        if (!shouldUseKey) {
            return
        }
        val privateKeyBytes = config.privateKey.orEmpty().toByteArray()

        val keyPair = runCatching { KeyPair.load(jsch, privateKeyBytes, null) }.getOrNull()
        if (keyPair == null || !keyPair.isEncrypted) {
            keyPair?.dispose()
            jsch.addIdentity("key", privateKeyBytes, null, null)
            return
        }

        try {
            var passphrase: String? = null
            // getPassphrase() only has a value once promptPassphrase() has been answered — from
            // the cache, or from the dialog. Mirrors how JSch drives the same UserInfo.
            if (userInfo.promptPassphrase("Passphrase for the SSH key")) {
                passphrase = userInfo.passphrase
            }
            if (passphrase == null) {
                throw ConnectionFailureException(
                    ConnectFailure.AUTH_KEY_PASSPHRASE,
                    IllegalStateException("Key is encrypted but no passphrase was provided.")
                )
            }

            val passphraseBytes = passphrase.toByteArray()
            val unlocked = try {
                keyPair.decrypt(passphraseBytes)
            } finally {
                passphraseBytes.fill(0)
            }
            if (!unlocked) {
                // Must not survive in the cache, or every later connect answers from it and the
                // dialog never reappears.
                (userInfo as? DialogUserInfo)?.forgetPassphrase()
                throw ConnectionFailureException(
                    ConnectFailure.AUTH_KEY_PASSPHRASE,
                    IllegalStateException("Incorrect passphrase for the SSH key.")
                )
            }

            jsch.addIdentity("key", privateKeyBytes, null, passphrase.toByteArray())
        } finally {
            keyPair.dispose()
        }
    }

    /**
     * Everything a session is given before it connects, resolved from the host it stands for.
     *
     * Each hop is a saved host with its own identity, methods and password, and this is where
     * that is decided. It exists as one value so the decision is testable on its own: the bug
     * being fixed here was the jump session configured from the *target's* plan, and a test that
     * checked only the plans would not notice it coming back — nothing between the plan and
     * `connect()` was covered.
     */
    internal data class SessionSetup(
        val username: String,
        val host: String,
        val port: Int,
        val hostKeyAlias: String,
        val preferredAuthentications: String,
        /** Null when the plan permits no password, or the host has none stored. */
        val password: String?,
        /** True for the bastion's session; names the hop in the keyboard-interactive dialog. */
        val isJumpHost: Boolean = false
    )

    internal fun targetSessionSetup(): SessionSetup {
        val authPlan = resolveAuthPlan(config)
        return SessionSetup(
            username = config.username,
            host = config.host,
            port = config.port,
            // Always alias the host-key check to the real endpoint, never the tunneled
            // 127.0.0.1/forwarded-port pair used when connecting through a jump host — otherwise
            // TOFU prompts and the known-hosts store would key off the wrong, meaningless host.
            hostKeyAlias = "${config.host}:${config.port}",
            preferredAuthentications = preferredAuthentications(authPlan),
            password = config.password.takeIf { authPlan.shouldUsePassword && it.isNotBlank() }
        )
    }

    /** Null when this host has no jump server, which is what tells [establishJumpSession] to skip. */
    internal fun jumpSessionSetup(): SessionSetup? {
        if (!config.hasJumpServer()) {
            return null
        }
        val jumpAuthPlan = resolveJumpAuthPlan(config)
        return SessionSetup(
            username = config.jumpUsername,
            host = config.jumpHost,
            port = config.jumpPort,
            hostKeyAlias = "${config.jumpHost}:${config.jumpPort}",
            preferredAuthentications = preferredAuthentications(jumpAuthPlan),
            password = config.jumpPassword.takeIf { jumpAuthPlan.shouldUsePassword && it.isNotBlank() },
            isJumpHost = true
        )
    }

    /**
     * [dialHost]/[dialPort] are separate from the setup's own address because the target is
     * reached through 127.0.0.1 and the forwarded port when a jump host is in play, while
     * everything it is verified and authenticated as still comes from the real host.
     */
    private fun openSession(
        jsch: JSch,
        setup: SessionSetup,
        dialHost: String,
        dialPort: Int
    ): Session {
        val createdSession = jsch.getSession(setup.username, dialHost, dialPort)
        // The String overload is deprecated in JSch 2.28.7; it encodes with Util.str2byte, which
        // is UTF-8, so toByteArray() hands over the same bytes.
        setup.password?.let { createdSession.setPassword(it.toByteArray()) }
        configureSession(createdSession, setup)
        createdSession.connect(CONNECTION_TIMEOUT_MS)
        return createdSession
    }

    private fun establishJumpSession(jsch: JSch): JumpSessionResult? {
        val setup = jumpSessionSetup() ?: return null
        val createdJumpSession = openSession(jsch, setup, setup.host, setup.port)
        val forwardedPort = createdJumpSession.setPortForwardingL(0, config.host, config.port)
        return JumpSessionResult(createdJumpSession, forwardedPort)
    }

    private fun establishTargetSession(jsch: JSch, targetHost: String, targetPort: Int): Session =
        openSession(jsch, targetSessionSetup(), targetHost, targetPort)

    private fun openShellChannel(createdSession: Session): ChannelShell {
        val channel = createdSession.openChannel("shell") as? ChannelShell
            ?: throw IllegalStateException("Unable to open shell channel")
        channel.setPty(true)
        channel.setPtyType("xterm")
        channel.connect(SHELL_CONNECT_TIMEOUT_MS)
        return channel
    }

    private data class ConnectedSessionPair(
        val targetSession: Session,
        val jumpSession: Session?,
        val jumpForwardedPort: Int?
    )

    private fun createConnectedSession(): ConnectedSessionPair {
        val jsch = JSch()
        val trackingRepo = SshKnownHosts.attach(jsch, knownHostsFile)
        if (userInfo is DialogUserInfo) {
            userInfo.jsch = jsch
            userInfo.trackingRepo = trackingRepo
        }
        val authPlan = resolveAuthPlan(config)
        // Identities are held per JSch instance and offered on every hop, so the key has to be
        // loaded when *either* hop wants it: a password-auth target in front of a key-auth
        // bastion would otherwise reach the bastion with nothing to offer. A jump preference of
        // KEY with no key configured throws here; swallowing it leaves the report to
        // establishJumpSession, which resolves the same plan inside the JUMP_FAILED try below.
        val jumpAuthPlan = if (config.hasJumpServer()) {
            runCatching { resolveJumpAuthPlan(config) }.getOrNull()
        } else {
            null
        }
        addPrivateKeyIdentity(jsch, authPlan.shouldUseKey || jumpAuthPlan?.shouldUseKey == true)
        targetKeyboardInteractive = null
        jumpKeyboardInteractive = null

        val jumpResult = if (config.hasJumpServer()) {
            try {
                establishJumpSession(jsch)
            } catch (e: Exception) {
                val reason = keyboardInteractiveFailure(jumpKeyboardInteractive, e, jumpAuthPlan)
                    ?: ConnectFailure.JUMP_FAILED
                throw ConnectionFailureException(reason, e)
            }
        } else null

        val targetHost = jumpResult?.let { "127.0.0.1" } ?: config.host
        val targetPort = jumpResult?.forwardedPort ?: config.port

        val targetSession = try {
            establishTargetSession(jsch, targetHost, targetPort)
        } catch (e: Exception) {
            jumpResult?.session?.disconnect()
            val reason = keyboardInteractiveFailure(targetKeyboardInteractive, e, authPlan)
                ?: classifyException(e, authPlan)
            throw ConnectionFailureException(reason, e)
        }

        return ConnectedSessionPair(targetSession, jumpResult?.session, jumpResult?.forwardedPort)
    }

    /**
     * The failure to report when an authentication failure followed a round the user was asked
     * to answer, or null to classify [e] as usual. Only an authentication failure qualifies — a
     * timeout or a dropped connection after the user answered is still that.
     */
    private fun keyboardInteractiveFailure(
        answerer: KeyboardInteractiveUserInfo?,
        e: Throwable,
        attempted: AuthPlan?
    ): ConnectFailure? {
        val outcome = answerer?.userOutcome ?: return null
        val isAuthFailure = classifyException(e, attempted).let {
            it == ConnectFailure.AUTH_PASSWORD || it == ConnectFailure.AUTH_KEY
        }
        return when {
            !isAuthFailure -> null
            outcome == KeyboardInteractiveUserInfo.UserOutcome.CANCELLED -> ConnectFailure.KEYBOARD_INTERACTIVE_CANCELLED
            outcome == KeyboardInteractiveUserInfo.UserOutcome.ANSWERED -> ConnectFailure.KEYBOARD_INTERACTIVE_REJECTED
            else -> null
        }
    }

    internal fun classifyException(
        e: Throwable,
        attempted: AuthPlan? = null
    ): ConnectFailure {
        val msg = e.message.orEmpty()
        val cause = e.cause
        return when {
            // Typed exceptions from JSch's own host-key check are authoritative — prefer them
            // over string matching, which stays below only as a fallback for synthetic/wrapped
            // exceptions that aren't the real typed subclasses.
            e is JSchChangedHostKeyException || e is JSchRevokedHostKeyException ->
                ConnectFailure.HOST_KEY_MISMATCH
            e is JSchUnknownHostKeyException ->
                ConnectFailure.HOST_KEY_UNTRUSTED
            msg.contains("HostKey", ignoreCase = true) && msg.contains("changed", ignoreCase = true) ->
                ConnectFailure.HOST_KEY_MISMATCH
            msg.contains("HostKey", ignoreCase = true) && msg.contains("reject", ignoreCase = true) ->
                ConnectFailure.HOST_KEY_UNTRUSTED
            msg.contains("Auth fail", ignoreCase = true) ||
            msg.contains("auth cancel", ignoreCase = true) ||
            msg.contains("userauth fail", ignoreCase = true) -> {
                // JSch's "Auth fail for methods 'publickey,password'" lists what the *server*
                // offers, not what failed, so the method names in it say nothing about the
                // cause. Whenever we know which methods were actually attempted, that decides;
                // the message heuristic below only covers callers that don't pass a plan.
                when {
                    attempted != null && !attempted.shouldUseKey -> ConnectFailure.AUTH_PASSWORD
                    attempted != null && !attempted.shouldUsePassword -> ConnectFailure.AUTH_KEY
                    msg.contains("publickey", ignoreCase = true) ||
                        msg.contains("auth cancel", ignoreCase = true) ||
                        msg.contains("key", ignoreCase = true) &&
                        !msg.contains("password", ignoreCase = true) -> ConnectFailure.AUTH_KEY
                    else -> ConnectFailure.AUTH_PASSWORD
                }
            }
            msg.contains("timeout", ignoreCase = true) ||
            msg.contains("timed out", ignoreCase = true) ||
            e is java.net.SocketTimeoutException || cause is java.net.SocketTimeoutException ->
                ConnectFailure.TIMEOUT
            msg.contains("Connection refused", ignoreCase = true) ||
            msg.contains("ECONNREFUSED", ignoreCase = true) ||
            msg.contains("UnknownHost", ignoreCase = true) ||
            msg.contains("Unable to resolve", ignoreCase = true) ||
            e is java.net.UnknownHostException || cause is java.net.UnknownHostException ||
            e is java.net.ConnectException || cause is java.net.ConnectException ->
                ConnectFailure.NETWORK
            msg.contains("shell channel", ignoreCase = true) ||
            msg.contains("channel is not opened", ignoreCase = true) ->
                ConnectFailure.CHANNEL_FAILED
            else -> ConnectFailure.UNKNOWN
        }
    }

    /**
     * The methods a session may offer, from its own plan.
     *
     * Identities live on the shared [JSch] instance and JSch's default
     * `PreferredAuthentications` includes `publickey`, so a plan's `shouldUseKey = false` only
     * takes effect if the session is told not to offer the key. That used to be implicit — the
     * key was simply never loaded — but it has to be loaded once either hop needs it, so the
     * restriction is now explicit per session. Without it a host set to Password would
     * authenticate with the key anyway, and a server with a low `MaxAuthTries` could run out of
     * attempts before password was reached.
     *
     * `keyboard-interactive` rides along with password, answered from the same stored password
     * by [KeyboardInteractiveUserInfo], and comes *after* it — the reverse of JSch's default
     * list. A server that accepts `password` is authenticated exactly as before the method could
     * be answered; one that offers only `keyboard-interactive` (PAM with
     * `PasswordAuthentication no`) now gets in. A wrong password costs one attempt per method
     * either way — the wrapper sends it once per session over `keyboard-interactive`, on top of
     * the `password` method's own attempt — so the order only decides which is tried first.
     * Rounds the stored password cannot answer (a one-time code, several prompts, an echo-on
     * prompt, a second password prompt) are put to the user in the "Server sign-in" dialog
     * (#191). The method is still listed only for plans that permit a password: a key-only host
     * offering `publickey,keyboard-interactive` two-factor is not reached yet.
     *
     * Every [AuthPlan] permits at least one method — [resolveAuthPlan] has no branch where both
     * are false — so this never produces an empty list.
     */
    internal fun preferredAuthentications(authPlan: AuthPlan): String = buildList {
        if (authPlan.shouldUseKey) {
            add("publickey")
        }
        if (authPlan.shouldUsePassword) {
            add("password")
            add("keyboard-interactive")
        }
    }.joinToString(",")

    private fun configureSession(session: Session, setup: SessionSetup) {
        session.setConfig("StrictHostKeyChecking", "ask")
        session.setConfig("PreferredAuthentications", setup.preferredAuthentications)
        session.setHostKeyAlias(setup.hostKeyAlias)
        val keyboardInteractive = KeyboardInteractiveUserInfo(
            delegate = userInfo,
            password = setup.password,
            hostLabel = setup.hostKeyAlias,
            isJumpHost = setup.isJumpHost
        )
        if (setup.isJumpHost) {
            jumpKeyboardInteractive = keyboardInteractive
        } else {
            targetKeyboardInteractive = keyboardInteractive
        }
        session.setUserInfo(keyboardInteractive)
        // JSch 2.28.7 allocates keyboard-interactive prompt arrays from the server's count
        // unchecked; this copy bounds it first. See the class comment.
        session.setConfig("userauth.keyboard-interactive", BOUNDED_KEYBOARD_INTERACTIVE)
        // Use Bouncy Castle for Ed25519 so ssh-ed25519 host keys work on all Android
        // versions. Android JCE only supports EdDSA from API 33; the BC implementation
        // works from the app's minSdk (26) onward.
        session.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        session.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        session.serverAliveInterval = SERVER_ALIVE_INTERVAL_MS
        session.serverAliveCountMax = SERVER_ALIVE_COUNT_MAX
    }

    override fun disconnect() {
        shellChannel?.disconnect()
        shellChannel = null
        runCatching { shellInput?.close() }
        shellInput = null
        session?.disconnect()
        session = null
        val activeJumpSession = jumpSession
        val forwardedPort = jumpForwardPort
        if (activeJumpSession != null && forwardedPort != null) {
            runCatching { activeJumpSession.delPortForwardingL(forwardedPort) }
        }
        activeJumpSession?.disconnect()
        jumpSession = null
        jumpForwardPort = null
        shellReaderThread = null
    }

    override fun isConnected(): Boolean = session?.isConnected == true && shellChannel?.isConnected == true

    override fun resizePty(col: Int, row: Int, widthPx: Int, heightPx: Int) {
        val activeChannel = shellChannel
        if (activeChannel != null && activeChannel.isConnected) {
            runCatching {
                activeChannel.setPtySize(col, row, widthPx, heightPx)
            }
        }
    }

    fun getConfig(): SshConnectionConfig = config

    /**
     * Execute a command on the remote host via a dedicated exec channel and return its output.
     *
     * Unlike [sendCommand] (which writes to the PTY shell and captures nothing), this method
     * opens a separate JSch exec channel, waits for the command to complete, and captures
     * both stdout and stderr. Use this for AI-driven command execution where the output must
     * be read back.
     *
     * @param command Shell command to run on the remote host.
     * @param timeoutMs Maximum time to wait for the command to finish before aborting.
     * @return [SshCommandResult] with [SshCommandResult.success] reflecting exit code 0,
     *   [SshCommandResult.exitStatus] set to the process exit code, and
     *   [SshCommandResult.message] containing the combined stdout/stderr output. Each of the
     *   two is kept through a [BoundedOutputBuffer], so a command that prints without end
     *   costs a fixed amount of memory; [onChunk] still receives all of stdout.
     */
    override fun execCommand(
        command: String,
        timeoutMs: Long,
        onChunk: ((String) -> Unit)?
    ): SshCommandResult {
        val activeSession = session
        if (activeSession == null || !activeSession.isConnected) {
            return SshCommandResult(false, null, NOT_CONNECTED, dispatched = false)
        }

        var channel: ChannelExec? = null
        // Flipped once the exec channel is open: from that point the command has been sent,
        // so later failures (timeout, read error) still count as dispatched.
        var dispatched = false
        return runCatching {
            channel = activeSession.openChannel("exec") as ChannelExec
            val ch = channel!!
            ch.setCommand(command)

            val stderrBuffer = BoundedOutputBuffer()
            val stderrStream = stderrBuffer.asUtf8OutputStream()
            ch.setErrStream(stderrStream)

            // inputStream must be obtained before connect()
            val stdout = ch.inputStream
            ch.connect(EXEC_CONNECT_TIMEOUT_MS)
            dispatched = true

            // Read output in a daemon thread so we can enforce a wall-clock timeout.
            // AtomicReference provides safe cross-thread exception propagation without
            // requiring the reader thread to hold any lock. Reading through InputStreamReader
            // (rather than copyTo a byte buffer) lets us hand chunks to onChunk as they arrive
            // instead of only surfacing output once the whole command has finished.
            val outputBuilder = BoundedOutputBuffer()
            val readerError = AtomicReference<Exception?>(null)
            val readerThread = Thread {
                try {
                    outputBuilder.readFrom(InputStreamReader(stdout, Charsets.UTF_8), onChunk)
                } catch (e: Exception) {
                    readerError.set(e)
                }
            }.apply {
                isDaemon = true
                name = "SshExecReader"
                start()
            }

            readerThread.join(timeoutMs)

            if (readerThread.isAlive) {
                // Timed out — disconnect to unblock the read.
                ch.disconnect()
                readerThread.join(1000)
                return@runCatching SshCommandResult(
                    false,
                    null,
                    "Command timed out after ${timeoutMs}ms",
                    dispatched = true
                )
            }

            readerError.get()?.let { throw it }

            // Wait for the channel to close so that SSH_MSG_CHANNEL_REQUEST (which carries
            // the exit status) has been processed. Without this, ch.exitStatus may return
            // the placeholder -1 even after the reader thread has finished.
            val closeDeadline = System.currentTimeMillis() + 1000
            while (!ch.isClosed && System.currentTimeMillis() < closeDeadline) {
                Thread.sleep(20)
            }

            val exitStatus = ch.exitStatus
            // Ends the stderr decoding: an incomplete last character becomes U+FFFD.
            stderrStream.close()
            val stdoutKept = outputBuilder.snapshot()
            val stderrKept = stderrBuffer.snapshot()
            val stdoutStr = stdoutKept.text.trim()
            val stderrStr = stderrKept.text.trim()

            val fullOutput = when {
                stdoutStr.isNotBlank() && stderrStr.isNotBlank() -> "$stdoutStr\n$stderrStr"
                stdoutStr.isNotBlank() -> stdoutStr
                stderrStr.isNotBlank() -> stderrStr
                else -> ""
            }

            SshCommandResult(
                exitStatus == 0,
                exitStatus,
                fullOutput,
                truncated = stdoutKept.truncated || stderrKept.truncated
            )
        }.getOrElse { error ->
            val message = error.message?.takeIf { it.isNotBlank() } ?: "Exec failed"
            SshCommandResult(false, null, message, dispatched = dispatched)
        }.also {
            runCatching { channel?.disconnect() }
        }
    }

    override fun sendCommand(command: String): SshCommandResult {
        val activeChannel = shellChannel
        val output = shellInput
        if (activeChannel == null || !activeChannel.isConnected || output == null) {
            return SshCommandResult(false, null, NOT_CONNECTED, dispatched = false)
        }

        return runCatching {
            val payload = if (command.endsWith("\n")) command else "$command\n"
            output.write(payload.toByteArray())
            output.flush()
            SshCommandResult(true, null, "Command sent")
        }.getOrElse { error ->
            val message = error.message?.takeIf { it.isNotBlank() } ?: "Command failed"
            SshCommandResult(false, null, message)
        }
    }

    override fun sendText(text: String): SshCommandResult {
        val activeChannel = shellChannel
        val output = shellInput
        if (activeChannel == null || !activeChannel.isConnected || output == null) {
            return SshCommandResult(false, null, NOT_CONNECTED, dispatched = false)
        }

        if (text.isEmpty()) {
            return SshCommandResult(true, null, "No input")
        }

        return runCatching {
            output.write(text.toByteArray())
            output.flush()
            SshCommandResult(true, null, "Input sent")
        }.getOrElse { error ->
            val message = error.message?.takeIf { it.isNotBlank() } ?: "Input failed"
            SshCommandResult(false, null, message)
        }
    }

    override fun sendCtrlC() {
        runCatching {
            shellInput?.apply {
                write(CTRL_C_ETX) // ETX (End of Text)
                flush()
            }
        }
    }

    override fun sendCtrlD() {
        runCatching {
            shellInput?.apply {
                write(CTRL_D_EOT) // EOT (End of Transmission)
                flush()
            }
        }
    }

    fun sftpUpload(remotePath: String, inputStream: InputStream): SftpUploadResult {
        var sessionPair: ConnectedSessionPair? = null
        var sftpChannel: ChannelSftp? = null
        return runCatching {
            val pair = createConnectedSession()
            sessionPair = pair

            val channel = pair.targetSession.openChannel("sftp") as? ChannelSftp
                ?: throw IllegalStateException("Unable to open SFTP channel")
            sftpChannel = channel
            channel.connect(SFTP_CONNECT_TIMEOUT_MS)
            channel.put(inputStream, remotePath, ChannelSftp.OVERWRITE)
            SftpUploadResult(true, "Upload complete")
        }.getOrElse { error ->
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "Upload failed"
            SftpUploadResult(false, message)
        }.also {
            runCatching { sftpChannel?.disconnect() }
            runCatching { sessionPair?.targetSession?.disconnect() }
            runCatching { sessionPair?.jumpSession?.disconnect() }
        }
    }

    /**
     * Download a file from the remote host into [outputStream] over a dedicated SFTP channel.
     *
     * Mirrors [sftpUpload]: opens its own session (independent of any interactive shell) so a
     * transfer can run without disturbing the terminal, and always tears the session down.
     * The caller owns [outputStream] and is responsible for closing it.
     */
    fun sftpDownload(remotePath: String, outputStream: OutputStream): SftpDownloadResult {
        var sessionPair: ConnectedSessionPair? = null
        var sftpChannel: ChannelSftp? = null
        return runCatching {
            val pair = createConnectedSession()
            sessionPair = pair

            val channel = pair.targetSession.openChannel("sftp") as? ChannelSftp
                ?: throw IllegalStateException("Unable to open SFTP channel")
            sftpChannel = channel
            channel.connect(SFTP_CONNECT_TIMEOUT_MS)
            channel.get(remotePath, outputStream)
            SftpDownloadResult(true, "Download complete")
        }.getOrElse { error ->
            // Leave the message empty when there's no specific detail so the UI can supply a
            // localized fallback, rather than coupling callers to a fixed English sentinel.
            SftpDownloadResult(false, error.message?.takeIf { it.isNotBlank() }.orEmpty())
        }.also {
            runCatching { sftpChannel?.disconnect() }
            runCatching { sessionPair?.targetSession?.disconnect() }
            runCatching { sessionPair?.jumpSession?.disconnect() }
        }
    }

    companion object {
        internal const val BOUNDED_KEYBOARD_INTERACTIVE = "com.jcraft.jsch.BoundedUserAuthKeyboardInteractive"
        private const val CONNECTION_TIMEOUT_MS = 10000
        private const val SHELL_CONNECT_TIMEOUT_MS = 10000
        private const val SFTP_CONNECT_TIMEOUT_MS = 10000
        private const val EXEC_CONNECT_TIMEOUT_MS = 10000
        const val EXEC_DEFAULT_TIMEOUT_MS = 30_000L
        private const val SERVER_ALIVE_INTERVAL_MS = 10000
        private const val SERVER_ALIVE_COUNT_MAX = 3
        private const val CTRL_C_ETX = 3
        private const val CTRL_D_EOT = 4
        private const val NOT_CONNECTED = "Not connected"
    }

    private fun startShellReader(
        inputStream: InputStream,
        onLine: (String) -> Unit,
        streamMode: Boolean,
        onConnectionClosed: (() -> Unit)? = null
    ) {
        shellReaderThread = Thread {
            try {
                if (streamMode) {
                    readShellOutputStream(inputStream, onLine)
                } else {
                    readShellOutput(inputStream, onLine)
                }
            } finally {
                onConnectionClosed?.invoke()
            }
        }.apply {
            isDaemon = true
            name = "SshShellReader"
            start()
        }
    }

    private fun readShellOutputStream(inputStream: InputStream, onData: (String) -> Unit) {
        val reader = InputStreamReader(inputStream)
        val buffer = CharArray(1024)

        try {
            while (true) {
                val read = reader.read(buffer)
                if (read == -1) {
                    break
                }
                onData(String(buffer, 0, read))
            }
        } finally {
            runCatching { reader.close() }
        }
    }

    private fun readShellOutput(inputStream: InputStream, onLine: (String) -> Unit) {
        val reader = InputStreamReader(inputStream)
        val buffer = CharArray(1024)
        val lineBuffer = StringBuilder()
        var lastWasCarriageReturn = false

        fun flushLine(includeNewline: Boolean) {
            if (lineBuffer.isNotEmpty()) {
                val payload = if (includeNewline) {
                    lineBuffer.toString() + "\n"
                } else {
                    lineBuffer.toString()
                }
                onLine(payload)
                lineBuffer.setLength(0)
            } else if (includeNewline) {
                onLine("\n")
            }
        }

        try {
            while (true) {
                val read = reader.read(buffer)
                if (read == -1) {
                    break
                }

                for (i in 0 until read) {
                    lastWasCarriageReturn = processShellChar(
                        ch = buffer[i],
                        lineBuffer = lineBuffer,
                        lastWasCarriageReturn = lastWasCarriageReturn,
                        flushLine = ::flushLine
                    )
                }

                val shouldFlush = runCatching { inputStream.available() == 0 }.getOrDefault(false)
                if (shouldFlush) {
                    flushLine(includeNewline = false)
                }
            }
        } finally {
            flushLine(includeNewline = false)
            runCatching { reader.close() }
        }
    }

    private fun processShellChar(
        ch: Char,
        lineBuffer: StringBuilder,
        lastWasCarriageReturn: Boolean,
        flushLine: (Boolean) -> Unit
    ): Boolean {
        return when (ch) {
            '\r' -> {
                flushLine(true)
                true
            }
            '\n' -> {
                if (!lastWasCarriageReturn) {
                    flushLine(true)
                }
                false
            }
            else -> {
                lineBuffer.append(ch)
                false
            }
        }
    }
}
