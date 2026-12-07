package app.rianstudio.norvel.companion

import androidx.annotation.StringRes
import app.rianstudio.norvel.design.R as DesignR
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val MAX_COMPANION_REFERENCES = 3
internal const val MAX_COMPANION_REFERENCE_BYTES = 6_144
internal const val MAX_COMPANION_TASK_INSTRUCTION_BYTES = 4_096

internal data class CreatedCompanionTask(val taskId: String, val instructionRevision: Int)

internal enum class CompanionReminderPreset(
    val label: String,
    val minutesFromNow: Long?,
    @param:StringRes val labelRes: Int,
) {
    NONE("No reminder", null, DesignR.string.norvel_reminder_none),
    IN_15_MIN("In 15 min", 15L, DesignR.string.norvel_reminder_15m),
    IN_1_HOUR("In 1 hour", 60L, DesignR.string.norvel_reminder_1h),
    IN_3_HOURS("In 3 hours", 180L, DesignR.string.norvel_reminder_3h),
    TOMORROW("Same time tomorrow", 1_440L, DesignR.string.norvel_reminder_tomorrow),
}

private val COMPANION_REMINDER_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
private val COLLAPSE_WHITESPACE_REGEX = Regex("\\s+")

internal fun companionTaskInstructionTooLong(text: String): Boolean =
    text.trim().toByteArray(Charsets.UTF_8).size > MAX_COMPANION_TASK_INSTRUCTION_BYTES

internal fun validCompanionTaskInstruction(text: String): Boolean = text.trim().let {
    it.isNotEmpty() &&
        Charsets.UTF_8.newEncoder().canEncode(it) &&
        it.toByteArray(Charsets.UTF_8).size <= MAX_COMPANION_TASK_INSTRUCTION_BYTES
}

internal fun defaultCompanionTaskInstruction(noteContent: String): String {
    val firstLine = noteContent
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .lineSequence()
        .map { it.trim().replace(COLLAPSE_WHITESPACE_REGEX, " ") }
        .firstOrNull { it.isNotEmpty() }
        ?: return ""
    val codePoints = firstLine.codePointCount(0, firstLine.length)
    val summary = if (codePoints <= 48) {
        firstLine
    } else {
        val endIndex = firstLine.offsetByCodePoints(0, 48)
        firstLine.substring(0, endIndex) + "…"
    }
    return "Organize: $summary"
}

internal fun formatCompanionReminderAt(
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val offset = zoned.offset.id
    val offsetLabel = if (offset == "Z") "UTC+00:00" else "UTC$offset"
    return "${COMPANION_REMINDER_FORMATTER.format(zoned)} ($offsetLabel)"
}

internal data class CompanionNoteRef(val memoryId: String, val revision: Int)

internal data class CompanionReferenceCandidate(
    val memoryId: String,
    val revision: Int,
    val excerpt: String,
    val related: Boolean,
)

internal data class CompanionReferenceDetail(
    val memoryId: String,
    val revision: Int,
    val content: String,
    val sourceKind: String,
)

internal fun companionReferenceBytes(references: List<CompanionReferenceDetail>): Int =
    references.sumOf { it.content.toByteArray(Charsets.UTF_8).size }

internal fun validCompanionReferences(references: List<CompanionReferenceDetail>): Boolean =
    references.size <= MAX_COMPANION_REFERENCES &&
        references.distinctBy { it.memoryId }.size == references.size &&
        references.all { it.revision >= 1 && it.content.isNotBlank() } &&
        companionReferenceBytes(references) <= MAX_COMPANION_REFERENCE_BYTES

internal class DialogueFailure(val code: String, val retryAfterSeconds: Int? = null) : Exception(code)

internal data class SavedCompanionNote(val memoryId: String, val revision: Int)

internal data class DialogueUsage(
    val inputTokens: Int,
    val outputTokens: Int,
    val cachedInputTokens: Int? = null,
) {
    fun displayText(): String = cachedInputTokens?.let {
        "Usage · Input $inputTokens ($it cached), Output $outputTokens tokens"
    } ?: "Usage · Input $inputTokens, Output $outputTokens tokens"

    fun toJson() = JsonObject().apply {
        addProperty("input_tokens", inputTokens)
        addProperty("output_tokens", outputTokens)
        cachedInputTokens?.let { addProperty("cached_input_tokens", it) }
    }
}

internal data class Exchange(val id: String, val question: String, val answer: String, val at: Long? = null)
internal data class Dialogue(
    val revision: Long,
    val recent: List<Exchange>,
    val enabled: Boolean,
    val summary: String = "",
    val providerLabel: String? = null,
    val lastUsage: DialogueUsage? = null,
    val supportsReferences: Boolean = false,
    val dueReviewCount: Int = 0,
    val supportsTimeZone: Boolean = false,
    val supportsImages: Boolean = false,
) {
    fun toJson() = JsonObject().apply {
        addProperty("revision", revision)
        addProperty("enabled", enabled)
        addProperty("summary", summary)
        providerLabel?.let { addProperty("provider_label", it) }
        lastUsage?.let { add("usage", it.toJson()) }
        if (supportsReferences) addProperty("supports_references", true)
        if (supportsTimeZone) addProperty("supports_time_zone", true)
        if (supportsImages) addProperty("supports_images", true)
        if (dueReviewCount > 0) addProperty("due_review_count", dueReviewCount)
        add("recent", recent.toJson())
    }
}

internal fun List<Exchange>.toJson() = JsonArray().apply {
    for (turn in this@toJson) add(JsonObject().apply {
        addProperty("id", turn.id)
        addProperty("question", turn.question)
        addProperty("answer", turn.answer)
        turn.at?.takeIf { it >= 0L }?.let { addProperty("at", it) }
    })
}

internal fun JsonArray.exchanges() = map { element ->
    val obj = element.asJsonObject
    Exchange(
        obj.get("id").asString,
        obj.get("question").asString,
        obj.get("answer").asString,
        obj.optionalNonNegativeLong("at"),
    )
}

private fun JsonObject.optionalProviderLabel(): String? {
    val raw = get("provider_label")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
    val trimmed = raw.trim()
    return trimmed.takeIf { it.isNotEmpty() && it.toByteArray(Charsets.UTF_8).size <= 128 }
}

private fun JsonObject.optionalNonNegativeLong(field: String): Long? {
    val primitive = get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asJsonPrimitive ?: return null
    val decimal = runCatching { primitive.asBigDecimal }.getOrNull() ?: return null
    val exact = runCatching { decimal.longValueExact() }.getOrNull() ?: return null
    return exact.takeIf { it >= 0L }
}

private fun JsonObject.optionalNonNegativeInt(field: String): Int? {
    val primitive = get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asJsonPrimitive ?: return null
    val decimal = runCatching { primitive.asBigDecimal }.getOrNull() ?: return null
    val exact = runCatching { decimal.intValueExact() }.getOrNull() ?: return null
    return exact.takeIf { it >= 0 }
}

private fun JsonObject.optionalUsage(): DialogueUsage? {
    val obj = get("usage")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val input = obj.optionalNonNegativeInt("input_tokens") ?: return null
    val output = obj.optionalNonNegativeInt("output_tokens") ?: return null
    val cachedElement = obj.get("cached_input_tokens")
    val cached = if (cachedElement == null || cachedElement.isJsonNull) {
        null
    } else {
        obj.optionalNonNegativeInt("cached_input_tokens")?.takeIf { it <= input } ?: return null
    }
    return DialogueUsage(input, output, cached)
}

internal fun JsonObject.dialogue() = Dialogue(
    get("revision").asLong,
    getAsJsonArray("recent").exchanges(),
    get("enabled").asBoolean,
    get("summary")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty(),
    optionalProviderLabel(),
    optionalUsage(),
    get("supports_references")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true,
    optionalNonNegativeInt("due_review_count") ?: 0,
    get("supports_time_zone")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true,
    get("supports_images")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true,
)
