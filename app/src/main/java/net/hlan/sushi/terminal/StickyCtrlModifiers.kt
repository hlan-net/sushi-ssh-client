package net.hlan.sushi.terminal

import org.connectbot.terminal.ModifierManager

/**
 * Lets the key row's Ctrl apply to the next key typed on the keyboard: the emulator's keyboard
 * handler asks here which modifiers are held, and says when a key has used them up.
 */
class StickyCtrlModifiers(
    private val isCtrlArmed: () -> Boolean,
    private val onConsumed: () -> Unit
) : ModifierManager {
    override fun isCtrlActive(): Boolean = isCtrlArmed()
    override fun isAltActive(): Boolean = false
    override fun isShiftActive(): Boolean = false
    override fun clearTransients() = onConsumed()
}
