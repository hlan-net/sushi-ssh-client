package net.hlan.sushi.terminal

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * State of the new terminal's status bar and key row. The session itself still lives in
 * `TerminalActivity`, which reports each change of it here through [onConnectionChanged].
 */
class EmulatorTerminalViewModel : ViewModel() {

    private val _state = MutableStateFlow(EmulatorTerminalUiState())
    val state: StateFlow<EmulatorTerminalUiState> = _state.asStateFlow()

    /** A session that is not connected takes no keys, so an armed Ctrl or an open menu goes with it. */
    fun onConnectionChanged(status: TerminalConnectionStatus, hostLabel: String?) {
        _state.update { current ->
            val connected = status == TerminalConnectionStatus.CONNECTED
            current.copy(
                status = status,
                hostLabel = hostLabel,
                ctrlArmed = current.ctrlArmed && connected,
                menuOpen = current.menuOpen && connected
            )
        }
    }

    /** Arms Ctrl for the next key; a second tap takes it back. */
    fun onCtrlTapped() {
        _state.update { if (it.canInput) it.copy(ctrlArmed = !it.ctrlArmed) else it }
    }

    /** A key was sent, with Ctrl if it was armed. Safe from any thread. */
    fun onModifiersConsumed() {
        _state.update { if (it.ctrlArmed) it.copy(ctrlArmed = false) else it }
    }

    fun onMenuRequested() {
        _state.update { if (it.canInput) it.copy(menuOpen = true) else it }
    }

    fun onMenuDismissed() {
        _state.update { if (it.menuOpen) it.copy(menuOpen = false) else it }
    }
}
