package net.hlan.sushi.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The "New terminal (beta)" switch in Settings. The choice is read when a session is opened, so
 * a terminal that is already open keeps the one it started with.
 */
class NewTerminalSettingViewModel(
    private val preference: NewTerminalPreference
) : ViewModel() {

    private val _state = MutableStateFlow(NewTerminalSettingUiState(enabled = preference.newTerminalEnabled))
    val state: StateFlow<NewTerminalSettingUiState> = _state.asStateFlow()

    fun onEnabledChange(enabled: Boolean) {
        preference.newTerminalEnabled = enabled
        _state.value = NewTerminalSettingUiState(enabled = enabled)
    }

    class Factory(private val preference: NewTerminalPreference) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            NewTerminalSettingViewModel(preference) as T
    }
}
