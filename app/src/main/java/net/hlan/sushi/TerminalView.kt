package net.hlan.sushi

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.text.Selection
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils

class TerminalView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var currentFgColor: Int? = null
    private var currentBgColor: Int? = null
    private val buffer = TerminalBuffer()
    var onInputText: ((String) -> Unit)? = null
    var renderAnsi: Boolean = true

    private var ansiPalette: IntArray? = null
    private var ansiBackgroundPalette: IntArray? = null

    var onSizeChangedListener: ((col: Int, row: Int, wp: Int, hp: Int) -> Unit)? = null

    companion object {
        /**
         * Enter as a terminal sends it: carriage return, not line feed. A shell takes either,
         * because the PTY turns CR into LF (`ICRNL`) while it is in cooked mode and readline
         * accepts both. A full-screen program in raw mode sees the byte itself, where LF is
         * Ctrl+J — "insert a newline" rather than "submit" in agent prompts such as Antigravity.
         */
        const val ENTER = "\r"

        /**
         * Cursor keys as xterm sends them with the cursor keypad in normal mode, which is what
         * readline expects for history. The app never enables DECCKM (`ESC [ ? 1 h`), so the
         * application-keypad forms (`ESC O A`) would not be the right thing to send.
         */
        const val CURSOR_UP = "\u001B[A"
        const val CURSOR_DOWN = "\u001B[B"

        /** Where the bright half of the palette starts, so 90-97 map past 30-37. */
        private const val BRIGHT_OFFSET = 8

        /** Normal 0-7 then bright 8-15, in ANSI order: black, red, green, yellow, blue, magenta, cyan, white. */
        internal val ANSI_COLOR_RES = intArrayOf(
            R.color.sushi_ansi_black, R.color.sushi_ansi_red,
            R.color.sushi_ansi_green, R.color.sushi_ansi_yellow,
            R.color.sushi_ansi_blue, R.color.sushi_ansi_magenta,
            R.color.sushi_ansi_cyan, R.color.sushi_ansi_white,
            R.color.sushi_ansi_bright_black, R.color.sushi_ansi_bright_red,
            R.color.sushi_ansi_bright_green, R.color.sushi_ansi_bright_yellow,
            R.color.sushi_ansi_bright_blue, R.color.sushi_ansi_bright_magenta,
            R.color.sushi_ansi_bright_cyan, R.color.sushi_ansi_bright_white
        )

        /** Backgrounds for SGR 40-47, in ANSI order. No bright half: 100-107 are not handled. */
        private val ANSI_BG_COLOR_RES = intArrayOf(
            R.color.sushi_ansi_bg_black, R.color.sushi_ansi_bg_red,
            R.color.sushi_ansi_bg_green, R.color.sushi_ansi_bg_yellow,
            R.color.sushi_ansi_bg_blue, R.color.sushi_ansi_bg_magenta,
            R.color.sushi_ansi_bg_cyan, R.color.sushi_ansi_bg_white
        )

        /** WCAG 2.1 AA for normal text; the floor a foreground is nudged to when a background is set. */
        private const val MIN_CONTRAST = 4.5

        /** Halvings of the blend range — 8 lands within 1/256, finer than a colour channel. */
        private const val BLEND_STEPS = 8
    }

    init {
        typeface = android.graphics.Typeface.MONOSPACE
        movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        isFocusable = true
        isFocusableInTouchMode = true
        setTextIsSelectable(true)
        setOnClickListener {
            requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onTextContextMenuItem(id: Int): Boolean {
        when (id) {
            android.R.id.paste -> {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = clipboard?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val text = clip.getItemAt(0).text
                    if (!text.isNullOrEmpty()) {
                        onInputText?.invoke(text.toString())
                    }
                }
                return true
            }
        }
        return super.onTextContextMenuItem(id)
    }

    /**
     * The keys a terminal owns rather than the text view, mapped once for both paths that can
     * deliver them: an IME's [InputConnection.sendKeyEvent] and [onKeyDown] for anything
     * dispatched to the view itself.
     */
    private fun shellInputFor(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> ENTER
        KeyEvent.KEYCODE_TAB -> "\t"
        KeyEvent.KEYCODE_DEL -> "\b"
        KeyEvent.KEYCODE_DPAD_UP -> CURSOR_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> CURSOR_DOWN
        else -> null
    }

    /**
     * A physical keyboard does not go through the input connection: its events are dispatched to
     * the focused view, and this one is a selectable [AppCompatTextView] with a movement method,
     * which answers the arrows by scrolling the log or walking the selection. Both swallow the
     * key before the shell ever sees it, so the terminal's own keys are claimed here first.
     *
     * Only while a shell is attached — with no [onInputText] the view is a log, and scrolling it
     * with the arrows is the right behaviour.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val send = onInputText
        val input = shellInputFor(keyCode)
        if (send != null && input != null) {
            send(input)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val value = text?.toString().orEmpty()
                if (value.isNotEmpty()) {
                    val normalized = when (value) {
                        "\n", "\r", "\r\n" -> ENTER
                        else -> value.replace("\r", "").replace("\n", "")
                    }
                    if (normalized.isNotEmpty()) {
                        onInputText?.invoke(normalized)
                    }
                }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action != KeyEvent.ACTION_DOWN) {
                    return true
                }
                shellInputFor(event.keyCode)?.let { onInputText?.invoke(it) }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0) {
                    repeat(beforeLength) {
                        onInputText?.invoke("\b")
                    }
                    return true
                }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val charWidth = paint.measureText("W")
        val fontMetrics = paint.fontMetrics
        val charHeight = fontMetrics.descent - fontMetrics.ascent

        val availableWidth = w - paddingLeft - paddingRight
        val availableHeight = h - paddingTop - paddingBottom

        val cols = if (charWidth > 0) (availableWidth / charWidth).toInt() else 0
        val rows = if (charHeight > 0) (availableHeight / charHeight).toInt() else 0

        if (cols > 0 && rows > 0) {
            onSizeChangedListener?.invoke(cols, rows, w, h)
        }
    }

    fun appendLog(text: String) {
        val dropped = buffer.append(text)
        updateText(renderedLength(dropped))
    }

    /**
     * Appends one of the app's own status lines, as opposed to [appendLog]'s stream of remote
     * output.
     *
     * Status strings carry no newline and [appendLog] only breaks a line when it sees a real
     * `\n`, so each status used to continue whatever was on screen — and the shell prompt that
     * arrived next continued it in turn, producing
     * `[Terminal] Connecting...Connected to ekho (larry@…) · ssh.larry@ekho:~ $` on one line.
     *
     * The text is put on a line of its own and terminated, adding neither a leading blank line
     * when the buffer already sits at the start of one nor a trailing one when the text ends in a
     * newline itself. Remote output keeps going through [appendLog], whose line discipline is the
     * remote's own.
     */
    fun appendLogLine(text: String) {
        val dropped = buffer.appendLine(text)
        updateText(renderedLength(dropped))
    }

    /** The rendered length of a raw prefix trimming dropped, for [updateText]'s selection math. */
    private fun renderedLength(droppedPrefix: String): Int =
        if (renderAnsi) parseAnsi(droppedPrefix).length else droppedPrefix.length

    /**
     * ANSI colour [index] (0-7 normal, 8-15 bright) in the palette for the current theme.
     *
     * These were the raw `Color` constants, which suit a terminal that is always dark. The
     * terminal now follows the system theme, and on a light background pure yellow reads at
     * 1.1:1 and white at 1.1:1 — invisible. Both palettes live in colors.xml, where the light one
     * clears 4.5:1 throughout and the dark one does too apart from ANSI black, the dim colour.
     *
     * Resolved lazily and cached: a theme change recreates the activity, and with it this view.
     */
    private fun ansiColor(index: Int): Int {
        ansiPalette?.let { return it[index] }
        val resolved = IntArray(ANSI_COLOR_RES.size) { context.getColor(ANSI_COLOR_RES[it]) }
        ansiPalette = resolved
        return resolved[index]
    }

    /**
     * The colour SGR 40-47 paints behind text.
     *
     * Deliberately not [ansiColor]: those entries are chosen to be read *on* the terminal
     * background, so using them as backgrounds put text on its own colour — `ESC[47m` in dark
     * mode painted #E6F1ED behind #E6F1ED text, and `ESC[40m` in light mode did the same in
     * reverse. Both rendered as blank space.
     */
    private fun ansiBackground(index: Int): Int {
        ansiBackgroundPalette?.let { return it[index] }
        val resolved = IntArray(ANSI_BG_COLOR_RES.size) { context.getColor(ANSI_BG_COLOR_RES[it]) }
        ansiBackgroundPalette = resolved
        return resolved[index]
    }

    /**
     * Shifts [foreground] toward white or black until it clears [MIN_CONTRAST] against
     * [background] — iTerm2's "minimum contrast" in miniature.
     *
     * The two palettes are each tuned against the terminal background, not against each other,
     * and SGR lets the remote pair any foreground with any background. `ESC[30;47m` is a legal
     * thing for a program to emit and would otherwise render at 1.09:1. Blending keeps the
     * colour's hue for as long as it can rather than replacing it outright, so output still
     * looks like what the remote asked for.
     */
    private fun readableOn(foreground: Int, background: Int): Int {
        if (ColorUtils.calculateContrast(foreground, background) >= MIN_CONTRAST) return foreground
        val target = if (ColorUtils.calculateLuminance(background) > 0.5) Color.BLACK else Color.WHITE
        var tooLittle = 0f
        var enough = 1f
        repeat(BLEND_STEPS) {
            val midpoint = (tooLittle + enough) / 2f
            if (ColorUtils.calculateContrast(ColorUtils.blendARGB(foreground, target, midpoint), background) >= MIN_CONTRAST) {
                enough = midpoint
            } else {
                tooLittle = midpoint
            }
        }
        // blendARGB truncates each channel rather than rounding, so the blend the search settled
        // on can land a hair under the floor. [target] itself always clears it against any of
        // these backgrounds, so it is the safe thing to fall back to.
        val nudged = ColorUtils.blendARGB(foreground, target, enough)
        return if (ColorUtils.calculateContrast(nudged, background) >= MIN_CONTRAST) nudged else target
    }

    fun getRawText(): String = buffer.text

    fun clearLog() {
        buffer.clear()
        currentFgColor = null
        currentBgColor = null
        text = ""
        scrollTo(0, 0)
    }

    private fun updateText(renderedCharsDropped: Int = 0) {
        val selStart = selectionStart
        val selEnd = selectionEnd
        val hasSelection = selStart >= 0 && selEnd >= 0 && selStart != selEnd

        val fullText = buffer.text
        currentFgColor = null
        currentBgColor = null
        val processedText = runCatching {
            if (renderAnsi) parseAnsi(fullText) else fullText
        }.getOrElse {
            fullText
        }
        
        text = processedText

        if (hasSelection) {
            val len = processedText.length
            val newStart = (selStart - renderedCharsDropped).coerceIn(0, len)
            val newEnd = (selEnd - renderedCharsDropped).coerceIn(0, len)
            if (newStart != newEnd) {
                val spannable = text as? Spannable
                if (spannable != null) {
                    Selection.setSelection(spannable, newStart, newEnd)
                }
            }
        }

        post {
            val scrollAmount = layout?.let {
                it.getLineTop(lineCount) - height + paddingBottom + paddingTop
            } ?: 0
            if (scrollAmount > 0) {
                scrollTo(0, scrollAmount)
            } else {
                scrollTo(0, 0)
            }
        }
    }

    private fun parseAnsi(rawText: String): CharSequence {
        // Strip out non-color ANSI escape sequences (e.g. cursor movements)
        val text = TerminalBuffer.ESCAPE_PATTERN.matcher(rawText).replaceAll("")

        val builder = SpannableStringBuilder()
        val matcher = TerminalBuffer.SGR_PATTERN.matcher(text)

        var lastEnd = 0

        while (matcher.find()) {
            val start = matcher.start()
            if (start > lastEnd) {
                val spanStart = builder.length
                builder.append(text.substring(lastEnd, start))
                applyColors(builder, spanStart, builder.length, currentFgColor, currentBgColor)
            }

            val codesStr = matcher.group(1)
            // Limit the number of codes processed to prevent DoS from crafted payloads
            val codes = if (codesStr.isNullOrEmpty()) listOf(0) else codesStr.split(';').take(10).mapNotNull { it.toIntOrNull() }

            for (code in codes) {
                when (code) {
                    0 -> { currentFgColor = null; currentBgColor = null }
                    in 30..37 -> currentFgColor = ansiColor(code - 30)
                    39 -> currentFgColor = null
                    in 40..47 -> currentBgColor = ansiBackground(code - 40)
                    49 -> currentBgColor = null
                    in 90..97 -> currentFgColor = ansiColor(code - 90 + BRIGHT_OFFSET)
                }
            }
            lastEnd = matcher.end()
        }

        if (lastEnd < text.length) {
            val spanStart = builder.length
            builder.append(text.substring(lastEnd))
            applyColors(builder, spanStart, builder.length, currentFgColor, currentBgColor)
        }

        return builder
    }

    private fun applyColors(builder: SpannableStringBuilder, start: Int, end: Int, fg: Int?, bg: Int?) {
        if (start == end) return
        // With no background set the foreground sits on whatever this view is painted on — in
        // activity_terminal.xml that is sushi_terminal_panel, which the palette is tuned against,
        // including ANSI black, left dim on purpose. Only a background introduces a pair that was
        // never measured.
        val foreground = if (bg == null) fg else readableOn(fg ?: currentTextColor, bg)
        foreground?.let { builder.setSpan(ForegroundColorSpan(it), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE) }
        bg?.let { builder.setSpan(BackgroundColorSpan(it), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }
}
