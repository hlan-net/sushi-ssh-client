package net.hlan.sushi.firstplay

/** What the wizard found when the chosen name was already taken. */
enum class ExistingPlay {
    NONE,

    /** The same Play this wizard makes, from an earlier run: it can be used as it is. */
    SAME,

    /** Some other Play; the user has to pick another name. */
    DIFFERENT
}
