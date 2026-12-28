package dev.ocapp.core.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lets the UI steer a run in progress: "Answer now" stops the research (including a sub-agent
 * already reading) and makes the lead write the best answer from what it has.
 */
class RunControl(
    /** What the model is told when asked to answer now; null = the user's "Answer now" wording. */
    val note: String? = null,
) {
    private val _answerNow = MutableStateFlow(false)
    val answerNow: StateFlow<Boolean> = _answerNow.asStateFlow()

    fun requestAnswerNow() {
        _answerNow.value = true
    }
}
