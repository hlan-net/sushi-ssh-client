package net.hlan.sushi

import android.text.InputType
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The run dialog's field for a Play parameter with a [PlayParameter.choicesCommand]: a text field
 * that stays editable throughout, with the choices discovered on the target offered as a
 * dropdown once they arrive. A slow or failing discovery leaves a field to type in, never a hang.
 *
 * [backendFor] returns the backend to run the discovery on, or null when the host has none to
 * offer without opening a connection of its own.
 */
class PlayChoiceField(
    private val activity: AppCompatActivity,
    private val memory: PlayChoiceMemory = PlayChoiceMemory(activity),
    private val backendFor: (SshConnectionConfig) -> TerminalBackend? = { host -> defaultBackend(activity, host) }
) {
    /** Fills [layout] with the field and starts the discovery; returns the field. */
    fun attach(
        layout: TextInputLayout,
        play: Play,
        parameter: PlayParameter,
        host: SshConnectionConfig
    ): EditText {
        val input = MaterialAutoCompleteTextView(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            threshold = 1
            parameter.default?.let { setText(it, false) }
        }
        layout.addView(input)
        layout.endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU

        val describedBy = layout.helperText
        val lastUsed = memory.lastUsed(host.id, play, parameter)
        val command = parameter.choicesCommand.orEmpty()
        val backend = backendFor(host)
        // Offered at once, so a slow discovery does not hold back the value used last time.
        input.setSimpleItems(PlayChoices.parse("", lastUsed).toTypedArray())
        if (backend == null) {
            layout.helperText = activity.getString(
                R.string.play_choices_needs_terminal,
                HostLabels.shortLabel(activity, host)
            )
            return input
        }

        layout.helperText = activity.getString(R.string.play_choices_searching)
        val discovery = activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { PlayChoices.load(backend, command, lastUsed) }
            when (result) {
                is PlayChoices.Result.Found -> {
                    input.setSimpleItems(result.choices.toTypedArray())
                    layout.helperText = if (result.choices.isEmpty()) {
                        activity.getString(R.string.play_choices_none)
                    } else {
                        describedBy
                    }
                }
                is PlayChoices.Result.Failed -> {
                    input.setSimpleItems(result.lastUsed.toTypedArray())
                    layout.helperText = activity.getString(R.string.play_choices_failed)
                }
            }
        }
        // The dialog closing ends the wait; the command itself runs out on its own timeout.
        input.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                discovery.cancel()
            }
        })
        return input
    }

    companion object {
        /**
         * The local shell runs a command without a session; an SSH host is asked only through
         * the terminal session already open on it — opening a connection from inside a dialog
         * would bring host-key and passphrase prompts with it.
         */
        fun defaultBackend(activity: AppCompatActivity, host: SshConnectionConfig): TerminalBackend? =
            if (host.kind == HostKind.LOCAL) {
                LocalShellBackend(activity)
            } else {
                TerminalSessionHolder.connectedBackendFor(host.id)
            }
    }
}
