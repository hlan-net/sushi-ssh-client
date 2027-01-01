package net.hlan.sushi.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.hlan.sushi.R

/** Test tag of the status bar's text. */
const val TERMINAL_BAR_STATUS_TAG = "terminal_bar_status"

/** Test tag of the status bar's one button: End, Connect or Reconnect. */
const val TERMINAL_BAR_ACTION_TAG = "terminal_bar_action"

/**
 * The new terminal's one line of chrome above the grid: which host, what state the session is
 * in, and the one thing to do about it. Replaces the status text and the full-width connect
 * button of the line-buffer terminal (Figma card `node-id=165-2`).
 */
@Composable
fun TerminalStatusBar(
    state: EmulatorTerminalUiState,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val textColor = colorResource(R.color.sushi_terminal_text)
    val statusText = stringResource(
        when (state.status) {
            TerminalConnectionStatus.DISCONNECTED -> R.string.terminal_bar_status_disconnected
            TerminalConnectionStatus.CONNECTING -> R.string.terminal_bar_status_connecting
            TerminalConnectionStatus.RETRYING -> R.string.terminal_bar_status_retrying
            TerminalConnectionStatus.CONNECTED -> R.string.terminal_bar_status_connected
            TerminalConnectionStatus.LOST -> R.string.terminal_bar_status_lost
        }
    )
    val dotColor = when (state.status) {
        TerminalConnectionStatus.CONNECTED -> colorResource(R.color.sushi_ansi_green)
        TerminalConnectionStatus.CONNECTING,
        TerminalConnectionStatus.RETRYING -> colorResource(R.color.sushi_ansi_yellow)
        TerminalConnectionStatus.LOST -> colorResource(R.color.sushi_ansi_red)
        TerminalConnectionStatus.DISCONNECTED -> textColor.copy(alpha = 0.4f)
    }
    val actionLabel = stringResource(
        when (state.status) {
            TerminalConnectionStatus.CONNECTED -> R.string.terminal_bar_end
            TerminalConnectionStatus.LOST -> R.string.action_reconnect_session
            else -> R.string.terminal_bar_connect
        }
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(dotColor, CircleShape)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = state.hostLabel
                ?.let { stringResource(R.string.terminal_bar_host_status, it, statusText) }
                ?: statusText,
            modifier = Modifier
                .weight(1f)
                .testTag(TERMINAL_BAR_STATUS_TAG),
            color = textColor,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TextButton(
            onClick = onAction,
            enabled = state.actionEnabled,
            modifier = Modifier.testTag(TERMINAL_BAR_ACTION_TAG),
            colors = ButtonDefaults.textButtonColors(
                contentColor = textColor,
                disabledContentColor = textColor.copy(alpha = 0.4f)
            )
        ) {
            Text(text = actionLabel)
        }
    }
}
