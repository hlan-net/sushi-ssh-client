package net.hlan.sushi.firstplay

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import net.hlan.sushi.AppThemeSettings
import net.hlan.sushi.TerminalActivity

/** Hosts [FirstPlayScreen]; all of the wizard's logic is in [FirstPlayViewModel]. */
class FirstPlayActivity : AppCompatActivity() {

    private val viewModel: FirstPlayViewModel by lazy {
        ViewModelProvider(
            this,
            FirstPlayViewModel.Factory(AppFirstPlayStore(applicationContext))
        )[FirstPlayViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppThemeSettings(this).applyAccentOverlay(this)
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            BackHandler(onBack = viewModel::back)
            FirstPlayScreen(
                state = state,
                actions = FirstPlayScreenActions(
                    onClose = viewModel::close,
                    onBack = viewModel::back,
                    onNext = viewModel::next,
                    onNameChange = viewModel::setName,
                    onCreate = viewModel::create,
                    onRun = viewModel::runPlay
                )
            )
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect(::handle)
            }
        }
    }

    private fun handle(event: FirstPlayEvent) {
        when (event) {
            is FirstPlayEvent.RunInTerminal ->
                startActivity(TerminalActivity.createPlayIntent(this, event.hostId, event.playName))
            FirstPlayEvent.Close -> finish()
        }
    }

    companion object {
        fun createIntent(context: Context): Intent = Intent(context, FirstPlayActivity::class.java)
    }
}
