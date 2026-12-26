package net.hlan.sushi.firstplay

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.hlan.sushi.HostKind
import net.hlan.sushi.HostLabels
import net.hlan.sushi.Play
import net.hlan.sushi.PlayDatabaseHelper
import net.hlan.sushi.R
import net.hlan.sushi.SshSettings

/** [FirstPlayStore] over the app's Play database and saved hosts. */
class AppFirstPlayStore(private val context: Context) : FirstPlayStore {

    override val playDescription: String
        get() = context.getString(R.string.first_play_description)

    override suspend fun findPlay(name: String): Play? = withContext(Dispatchers.IO) {
        PlayDatabaseHelper.getInstance(context).getPlayByName(name)
    }

    override suspend fun savePlay(play: Play): Play = withContext(Dispatchers.IO) {
        val db = PlayDatabaseHelper.getInstance(context)
        if (play.id != 0L && db.update(play) > 0) {
            return@withContext play
        }
        val id = db.insert(play.copy(id = 0))
        check(id > 0) { "Play was not saved" }
        play.copy(id = id)
    }

    override suspend fun localHost(): FirstPlayHost? = withContext(Dispatchers.IO) {
        SshSettings(context).getHosts()
            .firstOrNull { it.kind == HostKind.LOCAL }
            ?.let { FirstPlayHost(it.id, HostLabels.shortLabel(context, it)) }
    }
}
