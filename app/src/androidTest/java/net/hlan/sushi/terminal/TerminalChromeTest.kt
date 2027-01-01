package net.hlan.sushi.terminal

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.hlan.sushi.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The new terminal's status bar, key row and setting (Figma card `node-id=165-2`), each fed its
 * state directly: they are pure functions of it, and need neither a session nor the emulator.
 */
@RunWith(AndroidJUnit4::class)
class TerminalChromeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val connected = EmulatorTerminalUiState(
        status = TerminalConnectionStatus.CONNECTED,
        hostLabel = "pi@nappis"
    )

    @Test
    fun bar_connected_namesTheHostAndOffersEnd() {
        var actions = 0
        composeRule.setContent { TerminalStatusBar(state = connected, onAction = { actions++ }) }

        composeRule.onNodeWithTag(TERMINAL_BAR_STATUS_TAG).assertTextEquals(
            context.getString(
                R.string.terminal_bar_host_status,
                "pi@nappis",
                context.getString(R.string.terminal_bar_status_connected)
            )
        )
        composeRule.onNodeWithText(context.getString(R.string.terminal_bar_end)).assertExists()
        composeRule.onNodeWithTag(TERMINAL_BAR_ACTION_TAG).performClick()
        assertEquals(1, actions)
    }

    @Test
    fun bar_disconnected_offersConnect() {
        composeRule.setContent {
            TerminalStatusBar(state = connected.copy(status = TerminalConnectionStatus.DISCONNECTED), onAction = {})
        }

        composeRule.onNodeWithText(context.getString(R.string.terminal_bar_connect)).assertExists()
        composeRule.onNodeWithTag(TERMINAL_BAR_ACTION_TAG).assertIsEnabled()
    }

    @Test
    fun bar_lost_offersReconnect() {
        composeRule.setContent {
            TerminalStatusBar(state = connected.copy(status = TerminalConnectionStatus.LOST), onAction = {})
        }

        composeRule.onNodeWithText(context.getString(R.string.action_reconnect_session)).assertExists()
    }

    @Test
    fun bar_connecting_hasNothingToPress() {
        composeRule.setContent {
            TerminalStatusBar(state = connected.copy(status = TerminalConnectionStatus.CONNECTING), onAction = {})
        }

        composeRule.onNodeWithTag(TERMINAL_BAR_ACTION_TAG).assertIsNotEnabled()
    }

    @Test
    fun bar_withoutAHost_showsTheStatusAlone() {
        composeRule.setContent { TerminalStatusBar(state = EmulatorTerminalUiState(), onAction = {}) }

        composeRule.onNodeWithTag(TERMINAL_BAR_STATUS_TAG)
            .assertTextEquals(context.getString(R.string.terminal_bar_status_disconnected))
    }

    @Test
    fun keyRow_sendsEachKeyItShows() {
        val pressed = mutableListOf<TerminalKey>()
        var interrupts = 0
        composeRule.setContent {
            TerminalKeyRow(
                state = connected,
                actions = TerminalKeyRowActions(onKey = { pressed += it }, onInterrupt = { interrupts++ })
            )
        }

        val keys = listOf(
            TerminalKey.ESCAPE,
            TerminalKey.TAB,
            TerminalKey.LEFT,
            TerminalKey.DOWN,
            TerminalKey.UP,
            TerminalKey.RIGHT
        )
        keys.forEach { composeRule.onNodeWithTag(terminalKeyTag(it)).performScrollTo().performClick() }
        composeRule.onNodeWithTag(TERMINAL_KEY_INTERRUPT_TAG).performScrollTo().performClick()

        assertEquals(keys, pressed)
        assertEquals(1, interrupts)
    }

    @Test
    fun keyRow_ctrlShowsWhetherItIsArmed() {
        var taps = 0
        composeRule.setContent {
            TerminalKeyRow(
                state = connected.copy(ctrlArmed = true),
                actions = TerminalKeyRowActions(onCtrl = { taps++ })
            )
        }

        composeRule.onNodeWithTag(TERMINAL_KEY_CTRL_TAG).assertIsOn().performClick()
        assertEquals(1, taps)
    }

    @Test
    fun keyRow_withoutASession_isDisabled() {
        composeRule.setContent {
            TerminalKeyRow(state = EmulatorTerminalUiState(), actions = TerminalKeyRowActions())
        }

        composeRule.onNodeWithTag(terminalKeyTag(TerminalKey.ESCAPE)).assertIsNotEnabled()
        composeRule.onNodeWithTag(TERMINAL_KEY_CTRL_TAG).assertIsOff().assertIsNotEnabled()
        composeRule.onNodeWithTag(TERMINAL_KEY_MORE_TAG).assertIsNotEnabled()
    }

    @Test
    fun keyRow_menuHoldsPastePhrasesAndCtrlD() {
        val chosen = mutableListOf<String>()
        var requests = 0
        composeRule.setContent {
            TerminalKeyRow(
                state = connected.copy(menuOpen = true),
                actions = TerminalKeyRowActions(
                    onMenu = { requests++ },
                    onPaste = { chosen += "paste" },
                    onPhrases = { chosen += "phrases" },
                    onEndOfInput = { chosen += "ctrl-d" }
                )
            )
        }

        composeRule.onNodeWithText(context.getString(R.string.action_paste)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.action_phrases_short)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.action_send_ctrl_d)).performClick()

        assertEquals(listOf("paste", "phrases", "ctrl-d"), chosen)
        assertEquals(0, requests)
    }

    @Test
    fun keyRow_moreKeyAsksForTheMenu() {
        var requests = 0
        composeRule.setContent {
            TerminalKeyRow(state = connected, actions = TerminalKeyRowActions(onMenu = { requests++ }))
        }

        composeRule.onNodeWithText(context.getString(R.string.action_paste)).assertDoesNotExist()
        composeRule.onNodeWithTag(TERMINAL_KEY_MORE_TAG).performScrollTo().performClick()
        assertEquals(1, requests)
    }

    @Test
    fun setting_isOffAndTurnsOnAsOneRow() {
        val changes = mutableListOf<Boolean>()
        composeRule.setContent {
            NewTerminalSettingSection(state = NewTerminalSettingUiState(), onEnabledChange = { changes += it })
        }

        composeRule.onNodeWithText(context.getString(R.string.settings_new_terminal_title)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.settings_new_terminal_subtitle)).assertExists()
        composeRule.onNodeWithTag(NEW_TERMINAL_SETTING_TAG).assertIsOff().performClick()
        assertEquals(listOf(true), changes)
    }
}
