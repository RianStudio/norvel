package app.rianstudio.norvel.chat

import android.os.SystemClock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class FollowUpFailure(val code: String) : Exception(code)

internal data class CompanionReply(val text: String, val usage: ModelUsage? = null)

private val SENTENCE_TERMINALS = setOf('.', '!', '?', '\u3002', '\uFF01', '\uFF1F')

internal class CompanionModel(
    key: String, private val model: TextModel = DeepSeekChat(),
    private val now: () -> Long = SystemClock::elapsedRealtime,
    val providerLabel: String? = null,
    val supportsImages: Boolean = false,
    private val checkHost: () -> Unit,
) {
    @Volatile private var secret: String? = key

    fun close() { secret = null }

    private fun checkEnabled() {
        checkHost()
        if (secret == null) throw FollowUpFailure("FOLLOWUP_DISABLED")
    }

    suspend fun generate(messages: List<ModelMessage>, publish: ((String) -> Unit)?, verify: () -> Unit): CompanionReply {
        verify()
        checkEnabled()
        val credential = secret ?: throw FollowUpFailure("FOLLOWUP_DISABLED")
        return withTimeoutOrNull(40_000) {
            coroutineScope {
                val guard = launch {
                    while (true) {
                        delay(1_000)
                        checkEnabled()
                        verify()
                    }
                }
                try {
                    val reply = StringBuilder()
                    var lastPublish: Long? = null
                    var firstSentencePublished = false
                    var replyBytes = 0
                    var finished = false
                    var usage: ModelUsage? = null
                    model.stream(credential, messages).collect { event ->
                        checkEnabled()
                        when (event) {
                            is ModelEvent.Text -> {
                                replyBytes += event.value.encodeToByteArray().size
                                if (replyBytes > 8192) throw FollowUpFailure("MODEL_INCOMPLETE")
                                reply.append(event.value)
                                val time = now()
                                val endsFirstSentence = !firstSentencePublished && event.value.any { it in SENTENCE_TERMINALS }
                                if (publish != null && event.value.isNotEmpty() &&
                                    (endsFirstSentence || lastPublish?.let { time - it >= 250 } != false)) {
                                    verify()
                                    checkEnabled()
                                    publish(reply.toString())
                                    if (endsFirstSentence) firstSentencePublished = true
                                    lastPublish = time
                                }
                            }
                            is ModelEvent.Finish -> {
                                finished = !event.limited
                                usage = if (finished) event.usage else null
                            }
                        }
                    }
                    if (!finished || reply.isBlank()) throw FollowUpFailure("MODEL_INCOMPLETE")
                    verify()
                    checkEnabled()
                    CompanionReply(reply.toString(), usage)
                } finally { guard.cancel() }
            }
        } ?: throw FollowUpFailure("MODEL_TIMEOUT")
    }
}
