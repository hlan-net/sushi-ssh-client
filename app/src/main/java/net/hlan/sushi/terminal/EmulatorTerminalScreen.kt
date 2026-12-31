package net.hlan.sushi.terminal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.TextUnit
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.Terminal

/** Test tag of the emulator's terminal surface. */
const val EMULATOR_TERMINAL_TAG = "emulator_terminal"

/**
 * The new terminal below its status bar: the emulator's grid in all the space there is, and the
 * one key row under it. The grid takes soft- and hardware-keyboard input while the display
 * accepts it, scrolls back through its history on a drag and changes text size on a pinch.
 *
 * @param modifiers the key row's sticky Ctrl, as the emulator's keyboard handler reads it.
 */
@Composable
fun EmulatorTerminalScreen(
    state: EmulatorTerminalUiState,
    display: EmulatorTerminalDisplay,
    fontSize: TextUnit,
    modifiers: ModifierManager,
    keyActions: TerminalKeyRowActions,
    onPasteRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        Terminal(
            terminalEmulator = display.emulator,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag(EMULATOR_TERMINAL_TAG),
            initialFontSize = fontSize,
            backgroundColor = Color(display.palette.background),
            foregroundColor = Color(display.palette.foreground),
            keyboardEnabled = display.acceptsInput,
            focusRequester = display.focusRequester,
            modifierManager = modifiers,
            onPasteRequest = onPasteRequest
        )
        TerminalKeyRow(state = state, actions = keyActions)
    }
}
