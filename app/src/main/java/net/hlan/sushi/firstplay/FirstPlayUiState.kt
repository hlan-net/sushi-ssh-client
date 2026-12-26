package net.hlan.sushi.firstplay

data class FirstPlayUiState(
    val step: FirstPlayStep = FirstPlayStep.INTRO,
    val name: String = FirstPlayViewModel.DEFAULT_NAME,
    val nameMissing: Boolean = false,
    val existing: ExistingPlay = ExistingPlay.NONE,
    val isSaving: Boolean = false,
    val saveFailed: Boolean = false,
    /** Null until the Play is created, and after that only when no local shell host is saved. */
    val host: FirstPlayHost? = null
)
