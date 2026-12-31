package net.hlan.sushi.terminal

/** Whether sessions open on the new terminal (the emulator) instead of the line-buffer one. */
interface NewTerminalPreference {
    var newTerminalEnabled: Boolean
}
