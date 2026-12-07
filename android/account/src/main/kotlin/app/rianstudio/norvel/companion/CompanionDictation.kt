package app.rianstudio.norvel.companion

internal enum class CompanionDictationPhase { IDLE, LOADING, LISTENING, FINISHING }

internal data class CompanionDictationState(
    val phase: CompanionDictationPhase = CompanionDictationPhase.IDLE,
    val preview: String = "",
    val notice: String = "",
    val isError: Boolean = false,
) {
    val active: Boolean get() = phase != CompanionDictationPhase.IDLE
}

internal interface CompanionDictationController {
    val state: CompanionDictationState
    fun toggle(onTranscript: (String) -> Unit)
    fun stop(notice: String = "")
    fun release()
}

/**
 * Combines existing text draft with a newly transcribed sentence while enforcing the prompt byte limit.
 */
internal fun appendCompanionTranscript(currentDraft: String, transcript: String): Pair<String, Boolean> {
    val cleanTranscript = transcript.trim()
    if (cleanTranscript.isEmpty()) return currentDraft to false
    val combined = listOf(currentDraft.trimEnd(), cleanTranscript)
        .filter { it.isNotBlank() }
        .joinToString("\n")
    if (companionDraftTooLong(combined)) return currentDraft to true
    return combined to false
}
