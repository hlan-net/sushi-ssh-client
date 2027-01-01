package net.hlan.sushi.terminal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.hlan.sushi.R

/** Test tag of the whole "New terminal (beta)" row, which toggles as one. */
const val NEW_TERMINAL_SETTING_TAG = "new_terminal_setting"

/**
 * Settings → General → Terminal: the switch that opens sessions on the new terminal
 * (Figma card `node-id=165-2`).
 */
@Composable
fun NewTerminalSettingSection(
    state: NewTerminalSettingUiState,
    onEnabledChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(NEW_TERMINAL_SETTING_TAG)
            .toggleable(value = state.enabled, role = Role.Switch, onValueChange = onEnabledChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_new_terminal_title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.settings_new_terminal_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        // The row is the toggle; a second one on the switch would be read out twice.
        Switch(checked = state.enabled, onCheckedChange = null)
    }
}
