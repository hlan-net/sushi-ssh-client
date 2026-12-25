package net.hlan.sushi

import android.content.Context

/**
 * Remembers, per host, the value last used for a Play parameter that offers discovered choices,
 * so the picker can show it first. Plain preferences: these are directory names and the like.
 * A `secret` parameter is never remembered.
 */
class PlayChoiceMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun lastUsed(hostId: String, play: Play, parameter: PlayParameter): String? =
        prefs.getString(key(hostId, play, parameter), null)

    /** Stores the non-blank values of [parameters] that have a choices command and are not secret. */
    fun remember(hostId: String, play: Play, parameters: List<PlayParameter>, values: Map<String, String>) {
        val editor = prefs.edit()
        parameters
            .filter { remembers(it) }
            .forEach { parameter ->
                values[parameter.key]?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                    editor.putString(key(hostId, play, parameter), value)
                }
            }
        editor.apply()
    }

    private fun key(hostId: String, play: Play, parameter: PlayParameter) =
        listOf(hostId, play.name, parameter.key).joinToString(KEY_SEPARATOR)

    companion object {
        private const val PREFS_NAME = "play_choice_memory"

        // A unit separator cannot appear in a host id, a Play name typed in the editor, or a
        // parameter key, so three parts never run together into another entry's key.
        private const val KEY_SEPARATOR = "\u001F"

        fun remembers(parameter: PlayParameter): Boolean =
            !parameter.secret && !parameter.choicesCommand.isNullOrBlank()
    }
}
