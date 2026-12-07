package app.rianstudio.norvel.companion

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val COMPANION_AUTO_COMPRESS_TURNS = 6
internal const val COMPANION_AUTO_COMPRESS_BYTES = 12_288

private const val HEADING_ABOUT_YOU = "About You"
private const val HEADING_RAPPORT = "Rapport"
private const val HEADING_EXPERIENCES = "Shared Episodes & Emotions"
private const val HEADING_COMMITMENTS = "Current Commitments"

// Backward-compatible fallback headings for parsing legacy Chinese archives.
private const val LEGACY_HEADING_ABOUT_YOU = "关于你"
private const val LEGACY_HEADING_RAPPORT = "相处默契"
private const val LEGACY_HEADING_EXPERIENCES = "重要经历与情绪"
private const val LEGACY_HEADING_COMMITMENTS = "当前约定与未决事项"

private val CANONICAL_HEADINGS = listOf(
    HEADING_ABOUT_YOU,
    HEADING_RAPPORT,
    HEADING_EXPERIENCES,
    HEADING_COMMITMENTS,
)

private val TIME_ONLY_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val SAME_YEAR_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
private val FULL_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
private val SECTION_HEADING_REGEX = Regex("^##\\s+(.+?)\\s*$")

internal data class CompanionProfileSections(
    val aboutYou: String = "",
    val rapport: String = "",
    val experiences: String = "",
    val commitments: String = "",
    val extra: String = "",
    val structured: Boolean = false,
) {
    fun isEmpty(): Boolean =
        aboutYou.isBlank() && rapport.isBlank() && experiences.isBlank() && commitments.isBlank() && extra.isBlank()

    fun hasCanonicalContent(): Boolean =
        aboutYou.isNotBlank() || rapport.isNotBlank() || experiences.isNotBlank() || commitments.isNotBlank()

    fun toMarkdown(): String {
        val parts = mutableListOf<String>()
        fun addSection(title: String, body: String) {
            val trimmed = body.trim()
            if (trimmed.isNotEmpty()) parts += "## $title\n$trimmed"
        }
        addSection(HEADING_ABOUT_YOU, aboutYou)
        addSection(HEADING_RAPPORT, rapport)
        addSection(HEADING_EXPERIENCES, experiences)
        addSection(HEADING_COMMITMENTS, commitments)
        val trimmedExtra = extra.trim()
        if (trimmedExtra.isNotEmpty()) parts += trimmedExtra
        return parts.joinToString("\n\n")
    }
}

private enum class ProfileBucket {
    ABOUT_YOU,
    RAPPORT,
    EXPERIENCES,
    COMMITMENTS,
    EXTRA,
}

internal fun parseCompanionProfile(summary: String): CompanionProfileSections {
    val normalized = summary.replace("\r\n", "\n").replace('\r', '\n').trim()
    if (normalized.isEmpty()) return CompanionProfileSections(structured = true)

    val buckets = linkedMapOf<ProfileBucket, MutableList<String>>(
        ProfileBucket.ABOUT_YOU to mutableListOf(),
        ProfileBucket.RAPPORT to mutableListOf(),
        ProfileBucket.EXPERIENCES to mutableListOf(),
        ProfileBucket.COMMITMENTS to mutableListOf(),
        ProfileBucket.EXTRA to mutableListOf(),
    )
    var currentBucket = ProfileBucket.EXTRA
    var currentBuffer = StringBuilder()
    var canonicalHits = 0

    fun flushCurrent() {
        val block = currentBuffer.toString().trim()
        currentBuffer = StringBuilder()
        if (block.isNotEmpty()) {
            buckets.getValue(currentBucket).add(block)
        }
    }

    for (line in normalized.split('\n')) {
        val match = SECTION_HEADING_REGEX.matchEntire(line)
        if (match != null) {
            val heading = match.groupValues[1].trim()
            val target = when (heading) {
                HEADING_ABOUT_YOU, LEGACY_HEADING_ABOUT_YOU -> {
                    canonicalHits++
                    ProfileBucket.ABOUT_YOU
                }
                HEADING_RAPPORT, LEGACY_HEADING_RAPPORT -> {
                    canonicalHits++
                    ProfileBucket.RAPPORT
                }
                HEADING_EXPERIENCES, LEGACY_HEADING_EXPERIENCES -> {
                    canonicalHits++
                    ProfileBucket.EXPERIENCES
                }
                HEADING_COMMITMENTS, LEGACY_HEADING_COMMITMENTS -> {
                    canonicalHits++
                    ProfileBucket.COMMITMENTS
                }
                else -> ProfileBucket.EXTRA
            }
            flushCurrent()
            currentBucket = target
            if (target == ProfileBucket.EXTRA) {
                currentBuffer.append(line)
            }
        } else {
            if (currentBuffer.isNotEmpty()) currentBuffer.append('\n')
            currentBuffer.append(line)
        }
    }
    flushCurrent()

    if (canonicalHits == 0) {
        return CompanionProfileSections(extra = normalized, structured = false)
    }

    fun joinBucket(bucket: ProfileBucket): String = buckets.getValue(bucket).joinToString("\n\n")
    return CompanionProfileSections(
        aboutYou = joinBucket(ProfileBucket.ABOUT_YOU),
        rapport = joinBucket(ProfileBucket.RAPPORT),
        experiences = joinBucket(ProfileBucket.EXPERIENCES),
        commitments = joinBucket(ProfileBucket.COMMITMENTS),
        extra = joinBucket(ProfileBucket.EXTRA),
        structured = true,
    )
}

internal fun companionProfileCanonicalHeadings(): List<String> = CANONICAL_HEADINGS

internal fun companionRecentBytes(recent: List<Exchange>): Int =
    recent.sumOf { it.question.toByteArray(Charsets.UTF_8).size + it.answer.toByteArray(Charsets.UTF_8).size }

internal fun companionSummaryBytes(summary: String): Int =
    summary.trim().toByteArray(Charsets.UTF_8).size

internal fun formatKiB(bytes: Int): String =
    if (bytes >= 1024) String.format(Locale.US, "%.1f KiB", bytes / 1024.0) else "$bytes B"

internal fun formatExchangeTime(
    epochMillis: Long?,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
): String? {
    if (epochMillis == null || epochMillis < 0L) return null
    val turnTime = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    val nowTime = Instant.ofEpochMilli(nowMillis.coerceAtLeast(0L)).atZone(zoneId)
    val turnDate = turnTime.toLocalDate()
    val nowDate = nowTime.toLocalDate()
    return when {
        turnDate == nowDate -> "$todayLabel ${turnTime.format(TIME_ONLY_FORMATTER)}"
        turnDate == nowDate.minusDays(1) -> "$yesterdayLabel ${turnTime.format(TIME_ONLY_FORMATTER)}"
        turnDate.year == nowDate.year -> turnTime.format(SAME_YEAR_FORMATTER)
        else -> turnTime.format(FULL_DATE_FORMATTER)
    }
}
