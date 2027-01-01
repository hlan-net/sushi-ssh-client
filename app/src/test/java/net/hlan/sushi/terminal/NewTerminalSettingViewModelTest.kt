package net.hlan.sushi.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewTerminalSettingViewModelTest {

    private class FakePreference(override var newTerminalEnabled: Boolean) : NewTerminalPreference

    @Test
    fun state_startsFromTheStoredChoice() {
        assertFalse(NewTerminalSettingViewModel(FakePreference(false)).state.value.enabled)
        assertTrue(NewTerminalSettingViewModel(FakePreference(true)).state.value.enabled)
    }

    @Test
    fun turningItOn_isStoredAndShown() {
        val preference = FakePreference(false)
        val viewModel = NewTerminalSettingViewModel(preference)

        viewModel.onEnabledChange(true)

        assertTrue(preference.newTerminalEnabled)
        assertEquals(NewTerminalSettingUiState(enabled = true), viewModel.state.value)
    }

    @Test
    fun turningItOff_isStoredAndShown() {
        val preference = FakePreference(true)
        val viewModel = NewTerminalSettingViewModel(preference)

        viewModel.onEnabledChange(false)

        assertFalse(preference.newTerminalEnabled)
        assertFalse(viewModel.state.value.enabled)
    }
}
