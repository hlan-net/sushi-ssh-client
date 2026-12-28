package net.hlan.sushi.firstplay

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.hlan.sushi.Play

/**
 * The first-Play wizard (Figma `node-id=160-2`): explains what a Play is, saves one that runs
 * [COMMAND], and has it typed into a terminal on the local shell. The Play it leaves behind is an
 * ordinary one the user can edit and delete.
 */
class FirstPlayViewModel(private val store: FirstPlayStore) : ViewModel() {

    private val _state = MutableStateFlow(FirstPlayUiState())
    val state: StateFlow<FirstPlayUiState> = _state.asStateFlow()

    private val _events = Channel<FirstPlayEvent>(Channel.BUFFERED)
    val events: Flow<FirstPlayEvent> = _events.receiveAsFlow()

    /** The Play this wizard made or took over, so going back and on again does not make another. */
    private var saved: Play? = null

    fun next() {
        _state.update { if (it.step == FirstPlayStep.INTRO) it.copy(step = FirstPlayStep.CREATE) else it }
    }

    fun back() {
        if (_state.value.isSaving) {
            return
        }
        when (_state.value.step) {
            FirstPlayStep.INTRO, FirstPlayStep.DONE -> close()
            FirstPlayStep.CREATE -> _state.update { it.copy(step = FirstPlayStep.INTRO) }
            FirstPlayStep.RUN -> _state.update { it.copy(step = FirstPlayStep.CREATE) }
        }
    }

    fun close() {
        _events.trySend(FirstPlayEvent.Close)
    }

    fun setName(name: String) {
        _state.update {
            it.copy(name = name, nameMissing = false, existing = ExistingPlay.NONE, saveFailed = false)
        }
    }

    /**
     * Saves the Play and moves on to running it. When the name belongs to the same Play from an
     * earlier run, the first call reports [ExistingPlay.SAME] and a second one accepts it.
     */
    fun create() {
        val current = _state.value
        if (current.step != FirstPlayStep.CREATE || current.isSaving) {
            return
        }
        val name = current.name.trim()
        if (name.isEmpty()) {
            _state.update { it.copy(nameMissing = true) }
            return
        }
        _state.update { it.copy(isSaving = true, saveFailed = false) }
        viewModelScope.launch {
            try {
                val taken = store.findPlay(name)?.takeIf { it.id != saved?.id }
                val existing = when {
                    taken == null -> ExistingPlay.NONE
                    isWizardPlay(taken) -> ExistingPlay.SAME
                    else -> ExistingPlay.DIFFERENT
                }
                val accepted = existing == ExistingPlay.SAME && current.existing == ExistingPlay.SAME
                if (existing != ExistingPlay.NONE && !accepted) {
                    _state.update { it.copy(isSaving = false, existing = existing) }
                    return@launch
                }
                saved = taken ?: store.savePlay(playNamed(name))
                val host = store.localHost()
                _state.update {
                    it.copy(
                        step = FirstPlayStep.RUN,
                        name = name,
                        existing = ExistingPlay.NONE,
                        isSaving = false,
                        host = host
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Saving the first Play failed", e)
                _state.update { it.copy(isSaving = false, saveFailed = true) }
            }
        }
    }

    /** Runs the Play in the terminal; the last step is what the user comes back to. */
    fun runPlay() {
        val current = _state.value
        val play = saved
        val host = current.host
        val canRun = current.step == FirstPlayStep.RUN || current.step == FirstPlayStep.DONE
        if (!canRun || play == null || host == null) {
            return
        }
        _events.trySend(FirstPlayEvent.RunInTerminal(host.id, play.name))
        _state.update { it.copy(step = FirstPlayStep.DONE) }
    }

    private fun playNamed(name: String): Play =
        saved?.copy(name = name)
            ?: Play(
                name = name,
                description = store.playDescription,
                scriptTemplate = COMMAND,
                interactive = true
            )

    private fun isWizardPlay(play: Play): Boolean =
        !play.managed && play.interactive && play.scriptTemplate == COMMAND

    class Factory(private val store: FirstPlayStore) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = FirstPlayViewModel(store) as T
    }

    companion object {
        const val DEFAULT_NAME = "Uptime"
        const val COMMAND = "uptime"
        private const val TAG = "FirstPlayViewModel"
    }
}
