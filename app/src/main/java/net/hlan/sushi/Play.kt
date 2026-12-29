package net.hlan.sushi

import org.json.JSONArray
import org.json.JSONObject

data class Play(
    val id: Long = 0,
    val name: String,
    val description: String,
    val scriptTemplate: String,
    val parametersJson: String = "[]",
    val managed: Boolean = false,
    /**
     * Whether the rendered script is typed into the live terminal session instead of run on a
     * separate exec channel — for a program that runs for hours and needs a TTY. Such a Play has
     * no timeout and no captured output, and is never recorded in the command history.
     */
    val interactive: Boolean = false
)

data class PlayParameter(
    val key: String,
    val label: String,
    val required: Boolean = true,
    val secret: Boolean = false,
    val default: String? = null,
    val description: String? = null,
    val example: String? = null,
    /**
     * A command whose output lines are the values to pick from, run on the target over the exec
     * channel when the run dialog opens — the directories holding a marker file, for instance.
     * The field stays free text; null means no picker.
     */
    val choicesCommand: String? = null
) {
    /**
     * Whether the run dialog shows this parameter as a picker. A `secret` parameter never does:
     * its value would be listed in a dropdown and remembered in plain preferences.
     */
    val offersChoices: Boolean
        get() = !secret && !choicesCommand.isNullOrBlank()
}

object PlayParameters {
    private val placeholderRegex = Regex("\\{\\{\\s*([A-Za-z0-9_]+)\\s*\\}\\}")

    fun decode(json: String): List<PlayParameter> {
        if (json.isBlank()) {
            return emptyList()
        }
        return runCatching {
            val array = JSONArray(json)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val key = item.optString("key").trim()
                    if (key.isBlank()) {
                        continue
                    }
                    val label = item.optString("label").trim().ifBlank { key }
                    add(
                        PlayParameter(
                            key = key,
                            label = label,
                            required = item.optBoolean("required", true),
                            secret = item.optBoolean("secret", false),
                            default = item.optString("default").takeIf { it.isNotEmpty() },
                            description = item.optString("description").takeIf { it.isNotEmpty() },
                            example = item.optString("example").takeIf { it.isNotEmpty() },
                            choicesCommand = item.optString("choicesCommand").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encode(parameters: List<PlayParameter>): String {
        val array = JSONArray()
        parameters.forEach { parameter ->
            val obj = JSONObject()
                .put("key", parameter.key)
                .put("label", parameter.label)
                .put("required", parameter.required)
                .put("secret", parameter.secret)
            parameter.default?.let { obj.put("default", it) }
            parameter.description?.let { obj.put("description", it) }
            parameter.example?.let { obj.put("example", it) }
            parameter.choicesCommand?.let { obj.put("choicesCommand", it) }
            array.put(obj)
        }
        return array.toString()
    }

    fun inferFromTemplate(scriptTemplate: String): List<PlayParameter> {
        return placeholderRegex
            .findAll(scriptTemplate)
            .map { it.groupValues[1] }
            .distinct()
            .map { key ->
                PlayParameter(
                    key = key,
                    label = key.replace('_', ' ').replaceFirstChar { ch -> ch.uppercase() }
                )
            }
            .toList()
    }
}
