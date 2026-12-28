package net.hlan.sushi.firstplay

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.hlan.sushi.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** [FirstPlayScreen] as a function of its state; the logic is in `FirstPlayViewModelTest`. */
@RunWith(AndroidJUnit4::class)
class FirstPlayScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()

    private fun setScreen(state: FirstPlayUiState) {
        composeRule.setContent {
            FirstPlayScreen(
                state = state,
                actions = FirstPlayScreenActions(
                    onClose = { calls.add("close") },
                    onBack = { calls.add("back") },
                    onNext = { calls.add("next") },
                    onNameChange = { calls.add("name") },
                    onCreate = { calls.add("create") },
                    onRun = { calls.add("run") }
                )
            )
        }
    }

    private fun clickBoth() {
        composeRule.onNodeWithTag(FirstPlayScreenTestTags.PRIMARY_BUTTON).performClick()
        composeRule.onNodeWithTag(FirstPlayScreenTestTags.SECONDARY_BUTTON).performClick()
    }

    @Test
    fun intro_goesOnOrCloses() {
        setScreen(FirstPlayUiState(step = FirstPlayStep.INTRO))

        composeRule.onNodeWithText(context.getString(R.string.first_play_intro_title)).assertIsDisplayed()
        clickBoth()
        assertEquals(listOf("next", "close"), calls)
    }

    @Test
    fun create_showsTheCommand_andAnExistingPlayCanBeUsed() {
        setScreen(FirstPlayUiState(step = FirstPlayStep.CREATE, existing = ExistingPlay.SAME))

        composeRule.onNodeWithText(FirstPlayViewModel.COMMAND).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.first_play_use_existing)).assertIsDisplayed()
        clickBoth()
        assertEquals(listOf("create", "back"), calls)
    }

    @Test
    fun create_withTheNameTaken_showsTheError() {
        setScreen(FirstPlayUiState(step = FirstPlayStep.CREATE, existing = ExistingPlay.DIFFERENT))

        composeRule.onNodeWithText(context.getString(R.string.play_name_exists)).assertExists()
    }

    @Test
    fun run_withoutALocalShell_isDisabled() {
        setScreen(FirstPlayUiState(step = FirstPlayStep.RUN, host = null))

        composeRule.onNodeWithTag(FirstPlayScreenTestTags.PRIMARY_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun done_closesOrRunsAgain() {
        setScreen(FirstPlayUiState(step = FirstPlayStep.DONE, host = FirstPlayHost("id", "Local shell")))

        clickBoth()
        assertEquals(listOf("close", "run"), calls)
    }
}
