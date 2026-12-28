package net.hlan.sushi.firstplay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import net.hlan.sushi.R
import net.hlan.sushi.conversation.SushiComposeTheme

/** Compose test tags for [FirstPlayScreen]'s interactive elements. */
object FirstPlayScreenTestTags {
    const val PRIMARY_BUTTON = "first_play_primary_button"
    const val SECONDARY_BUTTON = "first_play_secondary_button"
    const val NAME_FIELD = "first_play_name_field"
}

/** The callbacks [FirstPlayScreen] reports user intent through. */
data class FirstPlayScreenActions(
    val onClose: () -> Unit,
    val onBack: () -> Unit,
    val onNext: () -> Unit,
    val onNameChange: (String) -> Unit,
    val onCreate: () -> Unit,
    val onRun: () -> Unit
)

/** The first-Play wizard (Figma `node-id=160-2`), one step at a time, as a function of [state]. */
@Composable
fun FirstPlayScreen(
    state: FirstPlayUiState,
    actions: FirstPlayScreenActions,
    modifier: Modifier = Modifier
) {
    SushiComposeTheme {
        Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (state.step) {
                    FirstPlayStep.INTRO -> IntroStep(actions)
                    FirstPlayStep.CREATE -> CreateStep(state, actions)
                    FirstPlayStep.RUN -> RunStep(state, actions)
                    FirstPlayStep.DONE -> DoneStep(state, actions)
                }
            }
        }
    }
}

@Composable
private fun IntroStep(actions: FirstPlayScreenActions) {
    StepTitle(FirstPlayStep.INTRO, stringResource(R.string.first_play_intro_title))
    BodyText(stringResource(R.string.first_play_intro_body))
    StepButtons(
        primary = stringResource(R.string.first_play_next),
        onPrimary = actions.onNext,
        secondary = stringResource(R.string.first_play_close),
        onSecondary = actions.onClose
    )
}

@Composable
private fun CreateStep(state: FirstPlayUiState, actions: FirstPlayScreenActions) {
    StepTitle(FirstPlayStep.CREATE, stringResource(R.string.first_play_create_title))
    val nameError = when {
        state.nameMissing -> stringResource(R.string.play_name_required)
        state.existing == ExistingPlay.DIFFERENT -> stringResource(R.string.play_name_exists)
        else -> null
    }
    OutlinedTextField(
        value = state.name,
        onValueChange = actions.onNameChange,
        label = { Text(stringResource(R.string.play_name_hint)) },
        singleLine = true,
        enabled = !state.isSaving,
        isError = nameError != null,
        supportingText = nameError?.let { { Text(it) } },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(FirstPlayScreenTestTags.NAME_FIELD)
    )
    OutlinedTextField(
        value = FirstPlayViewModel.COMMAND,
        onValueChange = {},
        readOnly = true,
        singleLine = true,
        label = { Text(stringResource(R.string.first_play_command_label)) },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth()
    )
    BodyText(stringResource(R.string.first_play_create_body))
    val usesExisting = state.existing == ExistingPlay.SAME
    if (usesExisting) {
        BodyText(stringResource(R.string.first_play_exists_body, state.name.trim()))
    }
    if (state.saveFailed) {
        ErrorText(stringResource(R.string.first_play_save_failed))
    }
    StepButtons(
        primary = stringResource(
            if (usesExisting) R.string.first_play_use_existing else R.string.first_play_create
        ),
        onPrimary = actions.onCreate,
        primaryEnabled = !state.isSaving,
        secondary = stringResource(R.string.play_param_back),
        onSecondary = actions.onBack
    )
}

@Composable
private fun RunStep(state: FirstPlayUiState, actions: FirstPlayScreenActions) {
    StepTitle(FirstPlayStep.RUN, stringResource(R.string.first_play_run_title))
    val host = state.host
    if (host == null) {
        ErrorText(stringResource(R.string.first_play_no_local_shell))
    } else {
        BodyText(stringResource(R.string.first_play_run_body, state.name, host.label))
    }
    StepButtons(
        primary = stringResource(R.string.action_run_play),
        onPrimary = actions.onRun,
        primaryEnabled = host != null,
        secondary = stringResource(R.string.play_param_back),
        onSecondary = actions.onBack
    )
}

@Composable
private fun DoneStep(state: FirstPlayUiState, actions: FirstPlayScreenActions) {
    StepTitle(FirstPlayStep.DONE, stringResource(R.string.first_play_done_title))
    BodyText(stringResource(R.string.first_play_done_body, state.host?.label.orEmpty(), state.name))
    StepButtons(
        primary = stringResource(R.string.first_play_done),
        onPrimary = actions.onClose,
        secondary = stringResource(R.string.first_play_run_again),
        onSecondary = actions.onRun
    )
}

@Composable
private fun StepTitle(step: FirstPlayStep, title: String) {
    Text(
        text = stringResource(R.string.first_play_step, step.ordinal + 1, FirstPlayStep.entries.size),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.secondary
    )
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun BodyText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun ErrorText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun StepButtons(
    primary: String,
    onPrimary: () -> Unit,
    secondary: String,
    onSecondary: () -> Unit,
    primaryEnabled: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onSecondary,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(FirstPlayScreenTestTags.SECONDARY_BUTTON)
        ) { Text(secondary) }
        Button(
            onClick = onPrimary,
            enabled = primaryEnabled,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(FirstPlayScreenTestTags.PRIMARY_BUTTON)
        ) { Text(primary) }
    }
}
