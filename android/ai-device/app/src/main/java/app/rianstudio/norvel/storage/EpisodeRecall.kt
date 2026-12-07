package app.rianstudio.norvel.storage

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

internal data class EpisodeScore(
    val episode: EpisodeMemory,
    val score: Double,
    val similarity: Double,
)

internal object EpisodeRecall {
    private const val DECAY_HALF_SCALE_DAYS = 45.0
    private const val MIN_SIMILARITY = 0.05
    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    fun tokenizeWeighted(text: String): Map<String, Double> {
        val weights = mutableMapOf<String, Double>()
        val lower = text.lowercase(Locale.ROOT)
        val asciiBuf = StringBuilder()
        val hanSeq = mutableListOf<Char>()

        fun flushAscii() {
            if (asciiBuf.length >= 2) {
                val term = asciiBuf.toString()
                weights[term] = (weights[term] ?: 0.0) + 1.4
            }
            asciiBuf.clear()
        }

        fun flushHan() {
            for (ch in hanSeq) {
                val uni = ch.toString()
                weights[uni] = (weights[uni] ?: 0.0) + 0.45
            }
            for (i in 0 until hanSeq.size - 1) {
                val bi = "${hanSeq[i]}${hanSeq[i + 1]}"
                weights[bi] = (weights[bi] ?: 0.0) + 1.6
            }
            hanSeq.clear()
        }

        for (ch in lower) {
            when {
                ch.isLetterOrDigit() && ch.code < 128 -> {
                    if (hanSeq.isNotEmpty()) flushHan()
                    asciiBuf.append(ch)
                }
                Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN -> {
                    if (asciiBuf.isNotEmpty()) flushAscii()
                    hanSeq.add(ch)
                }
                else -> {
                    if (asciiBuf.isNotEmpty()) flushAscii()
                    if (hanSeq.isNotEmpty()) flushHan()
                }
            }
        }
        if (asciiBuf.isNotEmpty()) flushAscii()
        if (hanSeq.isNotEmpty()) flushHan()
        return weights
    }

    fun rank(
        query: String,
        episodes: List<EpisodeMemory>,
        nowMillis: Long,
        minSimilarity: Double = MIN_SIMILARITY,
    ): List<EpisodeScore> {
        val active = episodes.filter { it.status == EPISODE_STATUS_ACTIVE }
        if (active.isEmpty() || query.isBlank()) return emptyList()

        val queryVec = tokenizeWeighted(query)
        if (queryVec.isEmpty()) return emptyList()

        val docVecs = active.map { ep ->
            ep to tokenizeWeighted("${ep.topics} ${ep.summary} ${ep.emotion}")
        }

        val docCount = docVecs.size.toDouble()
        val df = mutableMapOf<String, Int>()
        for ((_, vec) in docVecs) {
            for (term in vec.keys) {
                df[term] = (df[term] ?: 0) + 1
            }
        }

        fun idf(term: String): Double {
            val count = df[term] ?: 0
            return kotlin.math.max(0.4, ln(1.0 + docCount / (count + 1.0)))
        }

        val weightedQuery = queryVec.mapValues { (term, tf) -> tf * idf(term) }
        val queryNorm = sqrt(weightedQuery.values.sumOf { it * it })
        if (queryNorm <= 0.0) return emptyList()

        return docVecs.mapNotNull { (ep, rawDoc) ->
            if (rawDoc.isEmpty()) return@mapNotNull null
            var dot = 0.0
            var docNormSq = 0.0
            for ((term, tf) in rawDoc) {
                val subTf = if (tf <= 1.0) tf else 1.0 + ln(tf)
                val w = subTf * idf(term)
                docNormSq += w * w
                val qw = weightedQuery[term]
                if (qw != null) dot += w * qw
            }
            val docNorm = sqrt(docNormSq)
            if (docNorm <= 0.0) return@mapNotNull null
            val similarity = (dot / (queryNorm * docNorm)).coerceIn(0.0, 1.0)
            if (similarity < minSimilarity) return@mapNotNull null

            val ageDays = ((nowMillis - ep.eventAt).coerceAtLeast(0L)).toDouble() / 86_400_000.0
            val recency = exp(-ageDays / DECAY_HALF_SCALE_DAYS).coerceIn(0.15, 1.0)
            val importanceNorm = (ep.importance.coerceIn(1, 5)).toDouble() / 5.0
            val combined = 0.62 * similarity + 0.23 * importanceNorm + 0.15 * recency
            EpisodeScore(ep, combined, similarity)
        }.sortedWith(
            compareByDescending<EpisodeScore> { it.score }
                .thenByDescending { it.episode.eventAt }
                .thenByDescending { it.episode.episodeId },
        )
    }

    fun recall(
        query: String,
        episodes: List<EpisodeMemory>,
        nowMillis: Long,
        maxItems: Int = 4,
        maxBytes: Int = 2048,
    ): List<EpisodeMemory> {
        if (maxItems <= 0 || maxBytes <= 0) return emptyList()
        val ranked = rank(query, episodes, nowMillis)
        val out = mutableListOf<EpisodeMemory>()
        var usedBytes = 0
        for (scored in ranked) {
            if (out.size >= maxItems) break
            val epBytes = scored.episode.summary.toByteArray(Charsets.UTF_8).size +
                scored.episode.topics.toByteArray(Charsets.UTF_8).size + 48
            if (usedBytes + epBytes > maxBytes && out.isNotEmpty()) break
            out.add(scored.episode)
            usedBytes += epBytes
        }
        return out
    }

    fun formatRecalledEpisodes(
        episodes: List<EpisodeMemory>,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = episodes.joinToString("\n") { ep ->
        val date = Instant.ofEpochMilli(ep.eventAt).atZone(zoneId).format(DATE_FORMATTER)
        val metaParts = buildList {
            add(date)
            if (ep.emotion.isNotBlank()) add(ep.emotion)
            if (ep.topics.isNotBlank()) add(ep.topics)
        }
        "- [${metaParts.joinToString(" | ")}] ${ep.summary}"
    }
}
