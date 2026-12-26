package net.hlan.sushi.firstplay

import net.hlan.sushi.Play

/** What [FirstPlayViewModel] needs from the app's storage. Every function is main-safe. */
interface FirstPlayStore {
    val playDescription: String

    suspend fun findPlay(name: String): Play?

    /** Inserts [play], or updates it when it has an id. Returns it with its id; throws on failure. */
    suspend fun savePlay(play: Play): Play

    suspend fun localHost(): FirstPlayHost?
}
