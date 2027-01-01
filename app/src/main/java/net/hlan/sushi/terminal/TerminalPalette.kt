package net.hlan.sushi.terminal

import android.content.Context
import androidx.core.content.ContextCompat
import net.hlan.sushi.R

/**
 * The terminal's colours for the current theme, as ARGB ints: the default text and background,
 * and the sixteen ANSI colours in ANSI order (normal 0-7, bright 8-15).
 */
class TerminalPalette(
    val foreground: Int,
    val background: Int,
    val ansi: IntArray,
) {
    companion object {
        private val ANSI_COLOR_RES = intArrayOf(
            R.color.sushi_ansi_black, R.color.sushi_ansi_red,
            R.color.sushi_ansi_green, R.color.sushi_ansi_yellow,
            R.color.sushi_ansi_blue, R.color.sushi_ansi_magenta,
            R.color.sushi_ansi_cyan, R.color.sushi_ansi_white,
            R.color.sushi_ansi_bright_black, R.color.sushi_ansi_bright_red,
            R.color.sushi_ansi_bright_green, R.color.sushi_ansi_bright_yellow,
            R.color.sushi_ansi_bright_blue, R.color.sushi_ansi_bright_magenta,
            R.color.sushi_ansi_bright_cyan, R.color.sushi_ansi_bright_white
        )

        /** The same colour resources the line-buffer terminal draws with, light or dark. */
        fun from(context: Context): TerminalPalette = TerminalPalette(
            foreground = ContextCompat.getColor(context, R.color.sushi_terminal_text),
            background = ContextCompat.getColor(context, R.color.sushi_terminal_panel),
            ansi = IntArray(ANSI_COLOR_RES.size) { ContextCompat.getColor(context, ANSI_COLOR_RES[it]) },
        )
    }
}
