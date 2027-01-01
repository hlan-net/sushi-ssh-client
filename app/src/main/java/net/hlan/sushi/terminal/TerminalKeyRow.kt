package net.hlan.sushi.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import net.hlan.sushi.R

/** Test tag of a key that sends [key]. */
fun terminalKeyTag(key: TerminalKey): String = "terminal_key_${key.name.lowercase()}"

const val TERMINAL_KEY_CTRL_TAG = "terminal_key_ctrl"
const val TERMINAL_KEY_INTERRUPT_TAG = "terminal_key_interrupt"
const val TERMINAL_KEY_MORE_TAG = "terminal_key_more"

private val KeyShape = RoundedCornerShape(6.dp)

/**
 * The new terminal's one key row: the keys a phone keyboard lacks. Enter and Backspace are on
 * the keyboard and are not repeated here; what is used less often sits behind the last key
 * (Figma card `node-id=165-2`). The row scrolls sideways on a screen too narrow for it.
 */
@Composable
fun TerminalKeyRow(
    state: EmulatorTerminalUiState,
    actions: TerminalKeyRowActions,
    modifier: Modifier = Modifier
) {
    val enabled = state.canInput
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SendKey(TerminalKey.ESCAPE, stringResource(R.string.terminal_key_esc), enabled, actions)
        SendKey(TerminalKey.TAB, stringResource(R.string.terminal_key_tab), enabled, actions)
        KeyCap(
            label = stringResource(R.string.terminal_key_ctrl),
            enabled = enabled,
            highlighted = state.ctrlArmed,
            modifier = Modifier
                .testTag(TERMINAL_KEY_CTRL_TAG)
                .clip(KeyShape)
                .toggleable(
                    value = state.ctrlArmed,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { actions.onCtrl() }
                )
        )
        SendKey(
            TerminalKey.LEFT,
            stringResource(R.string.terminal_key_left),
            enabled,
            actions,
            stringResource(R.string.terminal_key_left_desc)
        )
        SendKey(
            TerminalKey.DOWN,
            stringResource(R.string.action_send_arrow_down),
            enabled,
            actions,
            stringResource(R.string.terminal_key_down_desc)
        )
        SendKey(
            TerminalKey.UP,
            stringResource(R.string.action_send_arrow_up),
            enabled,
            actions,
            stringResource(R.string.terminal_key_up_desc)
        )
        SendKey(
            TerminalKey.RIGHT,
            stringResource(R.string.terminal_key_right),
            enabled,
            actions,
            stringResource(R.string.terminal_key_right_desc)
        )
        KeyCap(
            label = stringResource(R.string.terminal_key_interrupt),
            enabled = enabled,
            modifier = Modifier
                .testTag(TERMINAL_KEY_INTERRUPT_TAG)
                .clip(KeyShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = actions.onInterrupt),
            description = stringResource(R.string.action_send_ctrl_c)
        )
        Box {
            KeyCap(
                label = stringResource(R.string.terminal_key_more),
                enabled = enabled,
                modifier = Modifier
                    .testTag(TERMINAL_KEY_MORE_TAG)
                    .clip(KeyShape)
                    .clickable(enabled = enabled, role = Role.Button, onClick = actions.onMenu),
                description = stringResource(R.string.terminal_key_more_desc)
            )
            DropdownMenu(expanded = state.menuOpen, onDismissRequest = actions.onMenuDismiss) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_paste)) },
                    onClick = actions.onPaste
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_phrases_short)) },
                    onClick = actions.onPhrases
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_send_ctrl_d)) },
                    onClick = actions.onEndOfInput
                )
            }
        }
    }
}

@Composable
private fun SendKey(
    key: TerminalKey,
    label: String,
    enabled: Boolean,
    actions: TerminalKeyRowActions,
    description: String? = null
) {
    KeyCap(
        label = label,
        enabled = enabled,
        modifier = Modifier
            .testTag(terminalKeyTag(key))
            .clip(KeyShape)
            .clickable(enabled = enabled, role = Role.Button) { actions.onKey(key) },
        description = description
    )
}

@Composable
private fun KeyCap(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    description: String? = null
) {
    val background = if (highlighted) MaterialTheme.colorScheme.primary else colorResource(R.color.sushi_terminal_panel)
    val content: Color = if (highlighted) MaterialTheme.colorScheme.onPrimary else colorResource(R.color.sushi_terminal_text)
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .background(background, KeyShape)
            .height(40.dp)
            .widthIn(min = 40.dp)
            .padding(horizontal = 10.dp)
            .then(
                if (description != null) {
                    Modifier.semantics { contentDescription = description }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = content,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1
        )
    }
}
