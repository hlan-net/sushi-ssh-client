package net.hlan.sushi

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.hlan.sushi.databinding.ActivityTerminalBinding

class TerminalActivity : AppCompatActivity() {
    private lateinit var binding: ActivityTerminalBinding
    private val sshSettings by lazy { SshSettings(this) }
    private val appThemeSettings by lazy { AppThemeSettings(this) }
    private val terminalLogRepository by lazy { TerminalLogRepository(this) }
    private val driveLogSettings by lazy { DriveLogSettings(this) }
    private val driveAuthManager by lazy { DriveAuthManager(this) }
    private val driveLogUploader by lazy { DriveLogUploader(this) }
    private val phraseDb by lazy { PhraseDatabaseHelper.getInstance(this) }

    /** The Play this terminal was opened to run; cleared once typed, so a reconnect does not repeat it. */
    private var pendingPlayName: String? = null

    private var sshClient: TerminalBackend? = null
    private var isConnecting = false
    private var isRetrying = false
    private var didLoseConnection = false
    private var lastConnectFailure: ConnectFailure? = null
    private var lastRawInput: String = ""
    private var lastRawInputAtMs: Long = 0L
    private var lastPrintableChunk: String = ""
    private var lastPrintableChunkAtMs: Long = 0L
    private val inputWriter = TerminalInputWriter()
    private val connectionMonitorHandler = Handler(Looper.getMainLooper())
    private val connectionMonitorRunnable = Runnable {
        monitorConnection()
    }
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op either way */ }

    private fun monitorConnection() {
        val client = sshClient
        if (!isConnecting && client != null && !client.isConnected()) {
            handleUnexpectedDisconnect()
        }
        connectionMonitorHandler.postDelayed(connectionMonitorRunnable, CONNECTION_MONITOR_INTERVAL_MS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppThemeSettings(this).applyAccentOverlay(this)
        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.terminalOutputText.textSize = appThemeSettings.getTerminalFontSize().sp

        binding.terminalOutputText.onSizeChangedListener = { col, row, wp, hp ->
            val client = sshClient
            if (client != null) {
                lifecycleScope.launch(Dispatchers.IO) { client.resizePty(col, row, wp, hp) }
            }
        }

        binding.terminalConnectButton.setOnClickListener {
            if (sshClient?.isConnected() == true) {
                disconnectTerminal()
            } else {
                connectTerminal()
            }
        }

        binding.terminalEnterButton.setOnClickListener {
            sendRaw(TerminalView.ENTER)
        }
        binding.terminalTabButton.setOnClickListener {
            sendRaw("\t")
        }
        binding.terminalBackspaceButton.setOnClickListener {
            sendRaw("\b")
        }
        binding.terminalArrowUpButton.setOnClickListener {
            sendRaw(TerminalView.CURSOR_UP)
        }
        binding.terminalArrowDownButton.setOnClickListener {
            sendRaw(TerminalView.CURSOR_DOWN)
        }
        binding.terminalCtrlCButton.setOnClickListener {
            sshClient?.let { client -> inputWriter.enqueue { client.sendCtrlC() } }
        }
        binding.terminalCtrlDButton.setOnClickListener {
            sshClient?.let { client -> inputWriter.enqueue { client.sendCtrlD() } }
        }

        binding.terminalPasteButton.setOnClickListener {
            pasteFromClipboard()
        }

        binding.terminalPhrasesButton.setOnClickListener {
            showPhrasePicker()
        }

        binding.terminalOutputText.onInputText = { text ->
            sendRaw(text)
        }

        updateUi()
        connectionMonitorHandler.postDelayed(connectionMonitorRunnable, CONNECTION_MONITOR_INTERVAL_MS)
        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            pendingPlayName = intent?.getStringExtra(EXTRA_PLAY_NAME)
        }
        if (intent?.getBooleanExtra(EXTRA_AUTO_CONNECT, false) == true) {
            connectTerminal()
        }
    }

    /**
     * Lets the "session active" notification actually show on Android 13+, where posting it
     * requires a runtime grant. The foreground service that keeps the SSH session alive in the
     * background still runs without it — this only affects whether the user sees it.
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        connectionMonitorHandler.removeCallbacks(connectionMonitorRunnable)
        disconnectTerminal()
        inputWriter.close()
    }

    private fun connectTerminal() {
        if (isConnecting) {
            return
        }
        val config = sessionConfig()
        if (config == null) {
            Toast.makeText(this, getString(R.string.ssh_missing_config), Toast.LENGTH_SHORT).show()
            return
        }

        isConnecting = true
        isRetrying = false
        didLoseConnection = false
        updateUi()
        binding.terminalOutputText.appendLogLine(getString(R.string.terminal_connect_attempt_log))

        lifecycleScope.launch(Dispatchers.IO) {
            val backend: TerminalBackend = when (config.kind) {
                HostKind.LOCAL -> LocalShellBackend(applicationContext)
                HostKind.SSH -> SshClient(config, newUserInfo(config), SshKnownHosts.file(applicationContext))
            }

            val firstAttempt = connectWith(backend, config)
            var client = firstAttempt.first
            var result = firstAttempt.second

            if (!result.success && config.kind == HostKind.SSH && result.reason.isRetryable) {
                withContext(Dispatchers.Main) {
                    isRetrying = true
                    updateUi()
                    binding.terminalOutputText.appendLogLine(
                        getString(R.string.terminal_connect_retry_log, CONNECT_RETRY_DELAY_MS)
                    )
                }

                delay(CONNECT_RETRY_DELAY_MS)

                val retryBackend: TerminalBackend = SshClient(config, newUserInfo(config), SshKnownHosts.file(applicationContext))
                val secondAttempt = connectWith(retryBackend, config)
                client = secondAttempt.first
                result = secondAttempt.second
            }

            withContext(Dispatchers.Main) {
                isConnecting = false
                isRetrying = false
                if (result.success) {
                    sshClient = client
                    didLoseConnection = false
                    lastConnectFailure = null
                    hideErrorBanner()
                    binding.terminalOutputText.appendLogLine(getString(R.string.session_connected_to, config.displayTarget()))
                    binding.terminalOutputText.requestFocus()

                    // Notify MainActivity that a terminal session is active. What it gets types
                    // through this terminal's queue, so a Play started from the Plays tab cannot
                    // land inside input still on its way from here.
                    TerminalSessionHolder.setActiveConnection(
                        QueuedTerminalBackend(client, inputWriter),
                        config,
                        client as? SshClient
                    )
                    // Every successful connect passes through here, which is what makes the
                    // startup command run again after a reconnect.
                    val playName = pendingPlayName
                    pendingPlayName = null
                    // Queued here, before updateUi() lets the user type, so that nothing typed
                    // right after connecting can land ahead of or inside these.
                    inputWriter.enqueue {
                        client.sendStartupCommand(config)
                        playName?.let { runPlay(it, client) }
                    }
                } else {
                    client.disconnect()
                    lastConnectFailure = result.reason
                    // Cancelling the server's sign-in dialog is the user's choice, not an error:
                    // the card (#191) shows no message for it.
                    if (result.reason == ConnectFailure.KEYBOARD_INTERACTIVE_CANCELLED) {
                        // An earlier attempt's banner would otherwise stay up and read as this one's.
                        hideErrorBanner()
                    } else {
                        binding.terminalOutputText.appendLogLine(getString(R.string.terminal_connect_failed_log, result.message))
                        showErrorBanner(result.reason, result.message, config)
                    }
                }
                updateUi()
            }
        }
    }

    /** The host this terminal was opened for, or the active one when the caller named none. */
    private fun sessionConfig(): SshConnectionConfig? {
        val hostId = intent?.getStringExtra(EXTRA_HOST_ID) ?: sshSettings.getActiveHostId()
        return sshSettings.getConfigOrNull(hostId)
    }

    /** Runs on [inputWriter]'s thread: the Play is typed into the shell like any other input. */
    private fun runPlay(name: String, client: TerminalBackend) {
        val play = PlayDatabaseHelper.getInstance(this).getPlayByName(name)?.takeIf { it.interactive } ?: return
        val result = PlayRunner.execute(play = play, backend = client, values = emptyMap(), onLine = {})
        if (!result.success) {
            runOnUiThread {
                Toast.makeText(this@TerminalActivity, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun newUserInfo(config: SshConnectionConfig): DialogUserInfo =
        DialogUserInfo(this, config.displayTarget(), KeyPassphraseCache(applicationContext))

    private fun showErrorBanner(reason: ConnectFailure, rawMessage: String, config: SshConnectionConfig) {
        val message = when (reason) {
            ConnectFailure.NETWORK -> getString(R.string.connect_error_network)
            ConnectFailure.TIMEOUT -> getString(R.string.connect_error_timeout)
            ConnectFailure.AUTH_KEY -> getString(R.string.connect_error_auth_key)
            ConnectFailure.AUTH_PASSWORD -> getString(R.string.connect_error_auth_password)
            ConnectFailure.AUTH_KEY_PASSPHRASE -> getString(R.string.connect_error_auth_key_passphrase)
            ConnectFailure.HOST_KEY_MISMATCH -> getString(R.string.connect_error_host_key_mismatch)
            ConnectFailure.HOST_KEY_UNTRUSTED -> getString(R.string.connect_error_host_key_untrusted)
            ConnectFailure.JUMP_FAILED -> getString(R.string.connect_error_jump_failed)
            ConnectFailure.CHANNEL_FAILED -> getString(R.string.connect_error_channel_failed)
            ConnectFailure.KEYBOARD_INTERACTIVE_REJECTED -> getString(R.string.connect_error_keyboard_interactive_rejected)
            ConnectFailure.KEYBOARD_INTERACTIVE_CANCELLED -> return
            ConnectFailure.UNKNOWN -> getString(R.string.connect_error_unknown, rawMessage)
        }
        binding.terminalErrorBannerText.text = message
        binding.terminalErrorBanner.visibility = android.view.View.VISIBLE

        val actionButton = binding.terminalErrorBannerAction
        when (reason) {
            ConnectFailure.NETWORK, ConnectFailure.TIMEOUT, ConnectFailure.UNKNOWN,
            ConnectFailure.AUTH_KEY_PASSPHRASE, ConnectFailure.HOST_KEY_UNTRUSTED,
            ConnectFailure.KEYBOARD_INTERACTIVE_REJECTED, ConnectFailure.KEYBOARD_INTERACTIVE_CANCELLED -> {
                actionButton.setText(R.string.action_retry)
                actionButton.visibility = android.view.View.VISIBLE
                actionButton.setOnClickListener { hideErrorBanner(); connectTerminal() }
            }
            ConnectFailure.AUTH_KEY -> {
                actionButton.setText(R.string.connect_error_action_try_password)
                actionButton.visibility = android.view.View.VISIBLE
                actionButton.setOnClickListener {
                    hideErrorBanner()
                    startActivity(Intent(this, HostEditActivity::class.java).putExtra(HostEditActivity.EXTRA_HOST_ID, config.id))
                }
            }
            ConnectFailure.AUTH_PASSWORD -> {
                actionButton.setText(R.string.connect_error_action_edit_credentials)
                actionButton.visibility = android.view.View.VISIBLE
                actionButton.setOnClickListener {
                    hideErrorBanner()
                    startActivity(Intent(this, HostEditActivity::class.java).putExtra(HostEditActivity.EXTRA_HOST_ID, config.id))
                }
            }
            ConnectFailure.JUMP_FAILED -> {
                actionButton.setText(R.string.connect_error_action_edit_jump_host)
                actionButton.visibility = android.view.View.VISIBLE
                actionButton.setOnClickListener {
                    hideErrorBanner()
                    startActivity(Intent(this, HostEditActivity::class.java).putExtra(HostEditActivity.EXTRA_HOST_ID, config.id))
                }
            }
            ConnectFailure.HOST_KEY_MISMATCH -> {
                actionButton.setText(R.string.connect_error_action_view_host_key)
                actionButton.visibility = android.view.View.VISIBLE
                actionButton.setOnClickListener {
                    hideErrorBanner()
                    startActivity(
                        Intent(this, HostKeysActivity::class.java)
                            .putExtra(HostKeysActivity.EXTRA_HOST_FILTER, config.host)
                    )
                }
            }
            ConnectFailure.CHANNEL_FAILED -> {
                actionButton.visibility = android.view.View.GONE
            }
        }
        binding.terminalErrorBannerDismiss.setOnClickListener { hideErrorBanner() }
    }

    private fun hideErrorBanner() {
        binding.terminalErrorBanner.visibility = android.view.View.GONE
    }

    private fun disconnectTerminal() {
        saveTerminalLog()
        sshClient?.disconnect()
        sshClient = null
        isConnecting = false
        
        // Notify MainActivity that the terminal session is gone
        TerminalSessionHolder.clearActiveConnection()
        didLoseConnection = false
        updateUi()
    }

    private fun handleUnexpectedDisconnect() {
        // The connected host's id, not sshSettings.getConfigOrNull() — the "active" host in
        // Settings can change while this session is still open. Read before
        // clearActiveConnection() below, which drops it.
        val hostId = TerminalSessionHolder.getActiveConfig()?.id
        val wasExpected = hostId != null && TerminalSessionHolder.consumeExpectedDisconnect(hostId)

        saveTerminalLog()
        sshClient?.disconnect()
        sshClient = null
        TerminalSessionHolder.clearActiveConnection()
        didLoseConnection = true
        if (wasExpected) {
            // A Play rebooted this host (ROADMAP.md v0.9.x) — this is not a connection error.
            binding.terminalOutputText.appendLogLine(getString(R.string.terminal_connection_lost_reboot_log))
        } else {
            binding.terminalOutputText.appendLogLine(getString(R.string.terminal_connection_lost_log))
            Toast.makeText(this, getString(R.string.terminal_connection_lost_toast), Toast.LENGTH_SHORT).show()
        }
        updateUi()
    }

    private fun saveTerminalLog() {
        val logContent = binding.terminalOutputText.getRawText()
        if (logContent.isBlank()) {
            return
        }
        terminalLogRepository.saveLog(logContent)
        uploadLogToDriveIfEnabled(logContent)
    }

    private fun uploadLogToDriveIfEnabled(logContent: String) {
        if (!driveLogSettings.isAlwaysSaveEnabled()) {
            return
        }
        val account = driveAuthManager.getSignedInAccount() ?: return
        driveLogUploader.uploadLog(account, logContent, DriveLogUploader.LogType.TERMINAL) { result ->
            val message = if (result.success) {
                getString(R.string.drive_upload_success)
            } else {
                getString(R.string.drive_upload_failed_detail, result.message)
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun sendRaw(input: String) {
        val client = sshClient
        if (client?.isConnected() != true || isConnecting) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (input == TerminalView.ENTER && lastRawInput == TerminalView.ENTER && now - lastRawInputAtMs < INPUT_DEDUP_WINDOW_MS) {
            return
        }

        if (shouldDropDuplicatePrintableChunk(input, now)) {
            return
        }

        lastRawInput = input
        lastRawInputAtMs = now

        inputWriter.enqueue {
            val result = client.sendText(input)
            if (!result.success) {
                runOnUiThread {
                    Toast.makeText(this@TerminalActivity, result.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun shouldDropDuplicatePrintableChunk(input: String, now: Long): Boolean {
        if (input.length < 2) {
            return false
        }

        if (input.any { it == '\n' || it == '\t' || it == '\b' || it.code < 0x20 }) {
            return false
        }

        val previous = lastPrintableChunk
        val isImmediateDuplicate = now - lastPrintableChunkAtMs < INPUT_DEDUP_WINDOW_MS &&
            previous.isNotEmpty() &&
            input.equals(previous, ignoreCase = true)

        lastPrintableChunk = input
        lastPrintableChunkAtMs = now
        return isImmediateDuplicate
    }

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val text = clip.getItemAt(0).text
            if (!text.isNullOrEmpty()) {
                sendRaw(text.toString())
            }
        }
    }

    private fun updateUi() {
        val connected = sshClient?.isConnected() == true
        binding.terminalStatusText.text = when {
            isRetrying -> getString(R.string.terminal_status_retrying)
            isConnecting -> getString(R.string.terminal_status_connecting)
            connected -> getString(R.string.terminal_status_connected)
            didLoseConnection -> getString(R.string.terminal_status_reconnect_needed)
            else -> getString(R.string.terminal_status_disconnected)
        }
        val hostLabel = sessionConfig()?.displayTarget()
        binding.terminalConnectButton.text = when {
            connected && hostLabel != null -> getString(R.string.action_end_session_host, hostLabel)
            connected -> getString(R.string.action_end_session)
            didLoseConnection -> getString(R.string.action_reconnect_session)
            hostLabel != null -> getString(R.string.action_start_session_host, hostLabel)
            else -> getString(R.string.action_start_session)
        }
        binding.terminalConnectButton.isEnabled = !isConnecting

        val canInput = connected && !isConnecting
        binding.terminalOutputText.isEnabled = canInput
        binding.terminalEnterButton.isEnabled = canInput
        binding.terminalTabButton.isEnabled = canInput
        binding.terminalBackspaceButton.isEnabled = canInput
        binding.terminalArrowUpButton.isEnabled = canInput
        binding.terminalArrowDownButton.isEnabled = canInput
        binding.terminalCtrlCButton.isEnabled = canInput
        binding.terminalCtrlDButton.isEnabled = canInput
        binding.terminalPasteButton.isEnabled = canInput
        binding.terminalPhrasesButton.isEnabled = canInput
    }

    private fun connectWith(backend: TerminalBackend, config: SshConnectionConfig): Pair<TerminalBackend, SshConnectResult> {
        val result = backend.connect(
            streamMode = true,
            onLine = { line ->
                runOnUiThread {
                    binding.terminalOutputText.appendLog(line)
                }
            },
            onConnectionClosed = {
                runOnUiThread {
                    if (!isConnecting && sshClient != null) {
                        handleUnexpectedDisconnect()
                    }
                }
            }
        )
        return backend to result
    }

    private fun showPhrasePicker() {
        PhrasePickerHelper.showPicker(this, phraseDb) { phrase ->
            binding.terminalOutputText.appendLogLine(getString(R.string.phrase_sent_log, phrase.name))
            sendRaw(phrase.command + TerminalView.ENTER)
        }
    }

    companion object {
        private const val EXTRA_AUTO_CONNECT = "extra_auto_connect"
        private const val EXTRA_HOST_ID = "extra_host_id"
        private const val EXTRA_PLAY_NAME = "extra_play_name"
        private const val CONNECTION_MONITOR_INTERVAL_MS = 1500L
        private const val CONNECT_RETRY_DELAY_MS = 1200L
        private const val INPUT_DEDUP_WINDOW_MS = 150L

        fun createIntent(context: Context, autoConnect: Boolean): Intent {
            return Intent(context, TerminalActivity::class.java).putExtra(EXTRA_AUTO_CONNECT, autoConnect)
        }

        /**
         * Connects to [hostId], without making it the active host, and types the interactive Play
         * called [playName] into the session. The Play must not need parameter values.
         */
        fun createPlayIntent(context: Context, hostId: String, playName: String): Intent =
            createIntent(context, autoConnect = true)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_PLAY_NAME, playName)
    }
}
