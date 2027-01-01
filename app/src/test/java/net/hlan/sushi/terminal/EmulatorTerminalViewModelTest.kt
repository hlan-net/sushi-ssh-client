package net.hlan.sushi.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulatorTerminalViewModelTest {

    private fun connected() = EmulatorTerminalViewModel().apply {
        onConnectionChanged(TerminalConnectionStatus.CONNECTED, "pi@nappis")
    }

    @Test
    fun initialState_isDisconnectedAndTakesNoKeys() {
        val state = EmulatorTerminalViewModel().state.value

        assertEquals(TerminalConnectionStatus.DISCONNECTED, state.status)
        assertFalse(state.canInput)
        assertTrue(state.actionEnabled)
    }

    @Test
    fun connectionChange_isShownWithItsHost() {
        val state = connected().state.value

        assertEquals(TerminalConnectionStatus.CONNECTED, state.status)
        assertEquals("pi@nappis", state.hostLabel)
        assertTrue(state.canInput)
    }

    @Test
    fun action_isDisabledOnlyWhileAnAttemptRuns() {
        val viewModel = EmulatorTerminalViewModel()

        TerminalConnectionStatus.entries.forEach { status ->
            viewModel.onConnectionChanged(status, null)
            val attempting = status == TerminalConnectionStatus.CONNECTING ||
                status == TerminalConnectionStatus.RETRYING
            assertEquals(status.name, !attempting, viewModel.state.value.actionEnabled)
        }
    }

    @Test
    fun ctrl_armsForOneKeyAndIsUsedUpByIt() {
        val viewModel = connected()

        viewModel.onCtrlTapped()
        assertTrue(viewModel.state.value.ctrlArmed)

        viewModel.onModifiersConsumed()
        assertFalse(viewModel.state.value.ctrlArmed)
    }

    @Test
    fun ctrl_secondTapTakesItBack() {
        val viewModel = connected()

        viewModel.onCtrlTapped()
        viewModel.onCtrlTapped()

        assertFalse(viewModel.state.value.ctrlArmed)
    }

    @Test
    fun ctrl_doesNotArmWithoutASession() {
        val viewModel = EmulatorTerminalViewModel()

        viewModel.onCtrlTapped()

        assertFalse(viewModel.state.value.ctrlArmed)
    }

    @Test
    fun losingTheSession_dropsAnArmedCtrlAndAnOpenMenu() {
        val viewModel = connected()
        viewModel.onCtrlTapped()
        viewModel.onMenuRequested()

        viewModel.onConnectionChanged(TerminalConnectionStatus.LOST, "pi@nappis")

        val state = viewModel.state.value
        assertFalse(state.ctrlArmed)
        assertFalse(state.menuOpen)
    }

    @Test
    fun aStatusRefreshWhileConnected_keepsAnArmedCtrl() {
        val viewModel = connected()
        viewModel.onCtrlTapped()

        viewModel.onConnectionChanged(TerminalConnectionStatus.CONNECTED, "pi@nappis")

        assertTrue(viewModel.state.value.ctrlArmed)
    }

    @Test
    fun menu_opensOnlyWithASessionAndCloses() {
        val idle = EmulatorTerminalViewModel()
        idle.onMenuRequested()
        assertFalse(idle.state.value.menuOpen)

        val viewModel = connected()
        viewModel.onMenuRequested()
        assertTrue(viewModel.state.value.menuOpen)
        viewModel.onMenuDismissed()
        assertFalse(viewModel.state.value.menuOpen)
    }

    @Test
    fun stickyModifiers_reportCtrlToTheKeyboardAndClearIt() {
        val viewModel = connected()
        val modifiers = StickyCtrlModifiers(
            isCtrlArmed = { viewModel.state.value.ctrlArmed },
            onConsumed = viewModel::onModifiersConsumed
        )
        assertFalse(modifiers.isCtrlActive())

        viewModel.onCtrlTapped()
        assertTrue(modifiers.isCtrlActive())
        assertFalse(modifiers.isAltActive())
        assertFalse(modifiers.isShiftActive())

        modifiers.clearTransients()
        assertFalse(modifiers.isCtrlActive())
    }
}
