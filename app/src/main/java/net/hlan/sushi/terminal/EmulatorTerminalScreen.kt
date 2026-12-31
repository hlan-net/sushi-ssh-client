package net.hlan.sushi.terminal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.TextUnit
import org.connectbot.terminal.Terminal

/** Test tag of the emulator's terminal surface. */
const val EMULATOR_TERMINAL_TAG = "emulator_terminal"

/**
 * The terminal emulator's surface: draws [display]'s grid, takes soft- and hardware-keyboard
 * input while the display accepts it, and resizes the grid to the space it is given.
 */
@Composable
fun EmulatorTerminalScreen(
    display: EmulatorTerminalDisplay,
    fontSize: TextUnit,
    onPasteRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Terminal(
        terminalEmulator = display.emulator,
        modifier = modifier
            .fillMaxSize()
            .testTag(EMULATOR_TERMINAL_TAG),
        initialFontSize = fontSize,
        backgroundColor = Color(display.palette.background),
        foregroundColor = Color(display.palette.foreground),
        keyboardEnabled = display.acceptsInput,
        focusRequester = display.focusRequester,
        onPasteRequest = onPasteRequest,
    )
}
