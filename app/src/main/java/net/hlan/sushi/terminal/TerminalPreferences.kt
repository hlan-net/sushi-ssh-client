package net.hlan.sushi.terminal

import android.content.Context

/** Terminal choices that are not secrets, in plain SharedPreferences. */
class TerminalPreferences(context: Context) : NewTerminalPreference {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Off until the user turns it on: the new terminal is a beta in v0.12.0. */
    override var newTerminalEnabled: Boolean
        get() = prefs.getBoolean(KEY_NEW_TERMINAL, false)
        set(value) {
            prefs.edit().putBoolean(KEY_NEW_TERMINAL, value).apply()
        }

    private companion object {
        const val PREFS_NAME = "sushi_terminal_prefs"
        const val KEY_NEW_TERMINAL = "new_terminal_enabled"
    }
}
