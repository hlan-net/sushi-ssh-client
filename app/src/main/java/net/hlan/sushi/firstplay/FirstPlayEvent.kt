package net.hlan.sushi.firstplay

/** One-off things [FirstPlayActivity] does for [FirstPlayViewModel]. */
sealed interface FirstPlayEvent {

    /** Open the terminal on [hostId] and type the Play called [playName] into it. */
    data class RunInTerminal(val hostId: String, val playName: String) : FirstPlayEvent

    data object Close : FirstPlayEvent
}
