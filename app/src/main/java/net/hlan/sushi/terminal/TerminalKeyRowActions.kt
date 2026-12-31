package net.hlan.sushi.terminal

/** What the new terminal's key row can ask for. */
class TerminalKeyRowActions(
    val onKey: (TerminalKey) -> Unit = {},
    val onCtrl: () -> Unit = {},
    val onInterrupt: () -> Unit = {},
    val onMenu: () -> Unit = {},
    val onMenuDismiss: () -> Unit = {},
    val onPaste: () -> Unit = {},
    val onPhrases: () -> Unit = {},
    val onEndOfInput: () -> Unit = {}
)
