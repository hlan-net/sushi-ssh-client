package net.hlan.sushi

import android.text.InputType
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The run dialog's field for a Play parameter that [offers choices][PlayParameter.offersChoices]:
 * a text field that stays editable throughout, with the choices discovered on the target offered
 * as a dropdown once they arrive. A slow or failing discovery leaves a field to type in, never a
 * hang.
 *
 * The helper text under the field says which of five states it is in:
 *
 * | State | Dropdown | Helper text |
 * |---|---|---|
 * | no backend | last used value | connect on the Terminal tab, or type |
 * | searching | last used value | looking for choices on the host |
 * | found some | last used value, then the command's lines | the parameter's own description |
 * | found none | last used value | nothing found, type a value |
 * | failed | last used value | could not list, type a value |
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

        val hostLabel = HostLabels.shortLabel(activity, host)
        // Whatever the caller put under the field — the parameter's description or example.
        val description = layout.helperText
        val lastUsed = memory.lastUsed(host.id, play, parameter)
        // Offered at once, so a slow discovery does not hold back the value used last time.
        input.setSimpleItems(PlayChoices.lastUsedOnly(lastUsed).toTypedArray())

        val backend = backendFor(host)
        if (backend == null) {
            layout.helperText = activity.getString(R.string.play_choices_needs_terminal, hostLabel)
            return input
        }

        layout.helperText = activity.getString(R.string.play_choices_searching, hostLabel)
        val discovery = activity.lifecycleScope.launch {
            val command = parameter.choicesCommand.orEmpty()
            val result = withContext(Dispatchers.IO) { PlayChoices.load(backend, command, lastUsed) }
            layout.helperText = when (result) {
                is PlayChoices.Result.Found -> {
                    input.setSimpleItems(result.choices.toTypedArray())
                    when {
                        result.choices.isEmpty() -> activity.getString(R.string.play_choices_none, hostLabel)
                        description.isNullOrBlank() -> activity.getString(R.string.play_choices_pick_or_type)
                        else -> description
                    }
                }
                // The dropdown keeps the last used value it was given above.
                PlayChoices.Result.Failed -> activity.getString(R.string.play_choices_failed, hostLabel)
            }
        }
        cancelWhenDetached(input, discovery)
        return input
    }

    /** The dialog closing ends the wait; the command itself runs out on its own timeout. */
    private fun cancelWhenDetached(view: View, job: Job) {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                job.cancel()
            }
        })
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
